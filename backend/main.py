from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import random
import threading
import time
from pathlib import Path
from typing import Any

from fastapi import FastAPI, Header, HTTPException, Request
from pydantic import BaseModel, Field


STATE_DIR = Path(__file__).resolve().parent / "state"
STATE_FILE = STATE_DIR / "model_state.json"
SUPPORTED_PROTOCOLS = ("stream_fedavg_v1", "secure_batch_v1")


def _bool_env(name: str, default: bool = False) -> bool:
    raw = os.getenv(name)
    if raw is None:
        return default
    return raw.strip().lower() in {"1", "true", "yes", "on"}


AUTH_REQUIRED = _bool_env("FL_AUTH_REQUIRED", default=False)
AUTH_WINDOW_SECONDS = max(60, min(1800, int(os.getenv("FL_AUTH_WINDOW_SECONDS", "300"))))
SECURE_BATCH_MIN_CLIENTS = max(2, min(50, int(os.getenv("FL_SECURE_BATCH_MIN_CLIENTS", "3"))))


class DeviceUpdateRequest(BaseModel):
    deviceId: str = Field(min_length=3, max_length=128)
    modelVersion: int = Field(ge=1)
    round: int = Field(ge=0)
    samples: int = Field(ge=1)
    aggregationProtocol: str = "stream_fedavg_v1"
    update: dict[str, dict[str, float]]
    differentialPrivacy: bool = False
    clientMetadata: dict[str, str] = Field(default_factory=dict)


class DeviceUpdateResponse(BaseModel):
    accepted: bool
    modelVersion: int
    round: int
    globalModel: dict[str, dict[str, float]]
    message: str = ""
    aggregationApplied: bool = True
    protocol: str = "stream_fedavg_v1"
    pendingClients: int | None = None
    requiredClients: int | None = None


class LatestModelResponse(BaseModel):
    modelVersion: int
    round: int
    globalModel: dict[str, dict[str, float]]


class AggregatorState(BaseModel):
    modelVersion: int = 1
    round: int = 0
    totalUpdates: int = 0
    uniqueDevices: list[str] = Field(default_factory=list)
    globalModel: dict[str, dict[str, float]] = Field(default_factory=dict)
    history: list[dict[str, Any]] = Field(default_factory=list)


app = FastAPI(title="Privacy Keyboard FL Aggregator", version="1.0.0")
lock = threading.Lock()
auth_lock = threading.Lock()
state = AggregatorState()
pending_secure_updates: list[dict[str, Any]] = []
used_nonces: dict[str, float] = {}
client_keys: dict[str, str] = {}


def _load_client_keys() -> dict[str, str]:
    raw_json = os.getenv("FL_CLIENT_KEYS_JSON", "").strip()
    if raw_json:
        try:
            payload = json.loads(raw_json)
            if isinstance(payload, dict):
                normalized: dict[str, str] = {}
                for key, value in payload.items():
                    key_id = str(key).strip()
                    secret = str(value).strip()
                    if key_id and secret:
                        normalized[key_id] = secret
                if normalized:
                    return normalized
        except Exception:
            pass

    key_id = os.getenv("FL_KEY_ID", "").strip()
    key_secret = os.getenv("FL_KEY_SECRET", "").strip()
    if key_id and key_secret:
        return {key_id: key_secret}

    # Local-development default for easier testing.
    return {"demo-client": "demo-secret"}


def _ensure_state_file() -> None:
    STATE_DIR.mkdir(parents=True, exist_ok=True)
    if not STATE_FILE.exists():
        STATE_FILE.write_text(state.model_dump_json(indent=2), encoding="utf-8")


def _load_state() -> None:
    global state
    _ensure_state_file()
    try:
        payload = json.loads(STATE_FILE.read_text(encoding="utf-8"))
        state = AggregatorState(**payload)
    except Exception:
        state = AggregatorState()


def _save_state() -> None:
    STATE_DIR.mkdir(parents=True, exist_ok=True)
    STATE_FILE.write_text(state.model_dump_json(indent=2), encoding="utf-8")


def _canonical_protocol(raw: str) -> str:
    protocol = str(raw or "").strip().lower()
    if protocol in SUPPORTED_PROTOCOLS:
        return protocol
    return ""


def _prune_nonces(now_epoch: int) -> None:
    cutoff = now_epoch - AUTH_WINDOW_SECONDS
    stale_keys = [nonce_key for nonce_key, seen_ts in used_nonces.items() if seen_ts < cutoff]
    for nonce_key in stale_keys:
        used_nonces.pop(nonce_key, None)


def _verify_auth_headers(
    *,
    raw_body: bytes,
    x_fl_key_id: str | None,
    x_fl_timestamp: str | None,
    x_fl_nonce: str | None,
    x_fl_signature: str | None,
) -> str:
    has_any_auth_header = any([x_fl_key_id, x_fl_timestamp, x_fl_nonce, x_fl_signature])
    if not AUTH_REQUIRED and not has_any_auth_header:
        return "anonymous"

    if not x_fl_key_id or not x_fl_timestamp or not x_fl_nonce or not x_fl_signature:
        raise HTTPException(status_code=401, detail="Missing signed-auth headers.")

    key_id = x_fl_key_id.strip()
    nonce = x_fl_nonce.strip()
    signature = x_fl_signature.strip()
    secret = client_keys.get(key_id)
    if not secret:
        raise HTTPException(status_code=401, detail="Unknown auth key id.")

    try:
        timestamp = int(x_fl_timestamp)
    except Exception as exc:
        raise HTTPException(status_code=401, detail="Invalid auth timestamp.") from exc

    now_epoch = int(time.time())
    if abs(now_epoch - timestamp) > AUTH_WINDOW_SECONDS:
        raise HTTPException(status_code=401, detail="Auth timestamp outside allowed window.")

    body_hash = hashlib.sha256(raw_body).hexdigest()
    signing_payload = f"{timestamp}\n{nonce}\n{body_hash}".encode("utf-8")
    expected_signature = base64.b64encode(
        hmac.new(secret.encode("utf-8"), signing_payload, hashlib.sha256).digest(),
    ).decode("ascii")

    if not hmac.compare_digest(signature, expected_signature):
        raise HTTPException(status_code=401, detail="Invalid request signature.")

    nonce_key = f"{key_id}:{nonce}"
    with auth_lock:
        _prune_nonces(now_epoch)
        if nonce_key in used_nonces:
            raise HTTPException(status_code=401, detail="Replay detected (nonce already used).")
        used_nonces[nonce_key] = now_epoch

    return key_id


def _sanitize_update(update: dict[str, dict[str, float]]) -> dict[str, dict[str, float]]:
    cleaned: dict[str, dict[str, float]] = {}
    for prev, next_map in update.items():
        prev_norm = (prev or "").strip().lower()
        if not prev_norm or len(prev_norm) > 32:
            continue

        scored: list[tuple[str, float]] = []
        for nxt, value in (next_map or {}).items():
            nxt_norm = (nxt or "").strip().lower()
            if not nxt_norm or len(nxt_norm) > 32:
                continue
            safe_value = max(0.0, min(float(value), 100.0))
            scored.append((nxt_norm, safe_value))

        if not scored:
            continue

        scored.sort(key=lambda item: item[1], reverse=True)
        cleaned[prev_norm] = {word: weight for word, weight in scored[:8]}

    return cleaned


def _merge_with_fedavg(incoming: dict[str, dict[str, float]], samples: int) -> None:
    # This is a streaming approximation of FedAvg suitable for demo and prototyping.
    blend = min(0.55, max(0.08, samples / 500.0))

    for prev_word, next_map in incoming.items():
        existing_next = state.globalModel.setdefault(prev_word, {})
        all_keys = set(existing_next.keys()) | set(next_map.keys())

        updated_next: dict[str, float] = {}
        for key in all_keys:
            old_value = float(existing_next.get(key, 0.0))
            new_value = float(next_map.get(key, 0.0))
            mixed = (old_value * (1.0 - blend)) + (new_value * blend)
            if mixed > 0.0005:
                updated_next[key] = mixed

        sorted_words = sorted(updated_next.items(), key=lambda item: item[1], reverse=True)[:8]
        state.globalModel[prev_word] = {word: round(score, 6) for word, score in sorted_words}


def _combine_secure_batch(batch: list[dict[str, Any]]) -> tuple[dict[str, dict[str, float]], int]:
    weighted_sums: dict[str, dict[str, float]] = {}
    total_samples = 0

    for entry in batch:
        weight = max(1, int(entry.get("samples", 1) or 1))
        total_samples += weight
        update = entry.get("update")
        if not isinstance(update, dict):
            continue

        for prev_word, next_map in update.items():
            if not isinstance(next_map, dict):
                continue
            target = weighted_sums.setdefault(str(prev_word), {})
            for next_word, value in next_map.items():
                target[str(next_word)] = target.get(str(next_word), 0.0) + (float(value) * weight)

    if total_samples <= 0:
        return {}, 0

    averaged = {
        prev_word: {
            next_word: score / total_samples
            for next_word, score in next_scores.items()
        }
        for prev_word, next_scores in weighted_sums.items()
    }
    return _sanitize_update(averaged), total_samples


def _compact_model(model: dict[str, dict[str, float]], max_contexts: int = 400) -> dict[str, dict[str, float]]:
    if len(model) <= max_contexts:
        return model

    contexts = sorted(
        model.items(),
        key=lambda item: sum(item[1].values()),
        reverse=True,
    )[:max_contexts]
    return {ctx: values for ctx, values in contexts}


@app.on_event("startup")
def startup() -> None:
    global client_keys
    client_keys = _load_client_keys()
    _load_state()


@app.get("/health")
def health() -> dict[str, Any]:
    with lock:
        secure_queue_size = len(pending_secure_updates)
    return {
        "ok": True,
        "modelVersion": state.modelVersion,
        "round": state.round,
        "contexts": len(state.globalModel),
        "authRequired": AUTH_REQUIRED,
        "secureBatchMinClients": SECURE_BATCH_MIN_CLIENTS,
        "secureQueueSize": secure_queue_size,
        "supportedProtocols": list(SUPPORTED_PROTOCOLS),
    }


@app.post("/federated/round/update", response_model=DeviceUpdateResponse)
async def federated_update(
    payload: DeviceUpdateRequest,
    request: Request,
    x_fl_key_id: str | None = Header(default=None, alias="X-FL-Key-Id"),
    x_fl_timestamp: str | None = Header(default=None, alias="X-FL-Timestamp"),
    x_fl_nonce: str | None = Header(default=None, alias="X-FL-Nonce"),
    x_fl_signature: str | None = Header(default=None, alias="X-FL-Signature"),
) -> DeviceUpdateResponse:
    raw_body = await request.body()
    auth_identity = _verify_auth_headers(
        raw_body=raw_body,
        x_fl_key_id=x_fl_key_id,
        x_fl_timestamp=x_fl_timestamp,
        x_fl_nonce=x_fl_nonce,
        x_fl_signature=x_fl_signature,
    )

    protocol = _canonical_protocol(payload.aggregationProtocol)
    if not protocol:
        return DeviceUpdateResponse(
            accepted=False,
            modelVersion=state.modelVersion,
            round=state.round,
            globalModel=_compact_model(state.globalModel),
            message=f"Unsupported aggregation protocol: {payload.aggregationProtocol}",
            aggregationApplied=False,
            protocol=str(payload.aggregationProtocol),
        )

    cleaned = _sanitize_update(payload.update)
    if not cleaned:
        return DeviceUpdateResponse(
            accepted=False,
            modelVersion=state.modelVersion,
            round=state.round,
            globalModel=_compact_model(state.globalModel),
            message="Rejected empty/invalid update payload.",
            aggregationApplied=False,
            protocol=protocol,
        )

    with lock:
        if payload.deviceId not in state.uniqueDevices:
            state.uniqueDevices.append(payload.deviceId)

        if protocol == "secure_batch_v1":
            pending_secure_updates.append(
                {
                    "deviceId": payload.deviceId,
                    "samples": payload.samples,
                    "update": cleaned,
                    "dp": payload.differentialPrivacy,
                    "auth": auth_identity,
                }
            )
            state.totalUpdates += 1

            pending_count = len(pending_secure_updates)
            if pending_count < SECURE_BATCH_MIN_CLIENTS:
                state.history.append(
                    {
                        "round": state.round,
                        "modelVersion": state.modelVersion,
                        "deviceId": payload.deviceId,
                        "samples": payload.samples,
                        "contexts": len(cleaned),
                        "dp": payload.differentialPrivacy,
                        "protocol": protocol,
                        "status": "queued",
                        "queued": pending_count,
                        "required": SECURE_BATCH_MIN_CLIENTS,
                        "auth": auth_identity,
                    }
                )
                state.history = state.history[-500:]
                _save_state()
                return DeviceUpdateResponse(
                    accepted=True,
                    modelVersion=state.modelVersion,
                    round=state.round,
                    globalModel=_compact_model(state.globalModel),
                    message=f"Secure batch queued ({pending_count}/{SECURE_BATCH_MIN_CLIENTS}).",
                    aggregationApplied=False,
                    protocol=protocol,
                    pendingClients=pending_count,
                    requiredClients=SECURE_BATCH_MIN_CLIENTS,
                )

            queued_batch = list(pending_secure_updates)
            pending_secure_updates.clear()
            combined_update, total_samples = _combine_secure_batch(queued_batch)
            if not combined_update:
                _save_state()
                return DeviceUpdateResponse(
                    accepted=False,
                    modelVersion=state.modelVersion,
                    round=state.round,
                    globalModel=_compact_model(state.globalModel),
                    message="Secure batch could not be aggregated (empty combined update).",
                    aggregationApplied=False,
                    protocol=protocol,
                )

            _merge_with_fedavg(combined_update, total_samples)
            state.round += 1
            state.modelVersion += 1
            state.history.append(
                {
                    "round": state.round,
                    "modelVersion": state.modelVersion,
                    "deviceId": payload.deviceId,
                    "samples": total_samples,
                    "contexts": len(combined_update),
                    "dp": payload.differentialPrivacy,
                    "protocol": protocol,
                    "status": "aggregated",
                    "batchSize": len(queued_batch),
                    "auth": auth_identity,
                }
            )
            state.history = state.history[-500:]
            _save_state()
            return DeviceUpdateResponse(
                accepted=True,
                modelVersion=state.modelVersion,
                round=state.round,
                globalModel=_compact_model(state.globalModel),
                message=f"Secure batch aggregated from {len(queued_batch)} clients.",
                aggregationApplied=True,
                protocol=protocol,
                pendingClients=0,
                requiredClients=SECURE_BATCH_MIN_CLIENTS,
            )

        _merge_with_fedavg(cleaned, payload.samples)
        state.totalUpdates += 1
        state.round += 1
        state.modelVersion += 1

        state.history.append(
            {
                "round": state.round,
                "modelVersion": state.modelVersion,
                "deviceId": payload.deviceId,
                "samples": payload.samples,
                "contexts": len(cleaned),
                "dp": payload.differentialPrivacy,
                "protocol": protocol,
                "status": "aggregated",
                "auth": auth_identity,
            }
        )
        state.history = state.history[-500:]
        _save_state()

        compact = _compact_model(state.globalModel)
        return DeviceUpdateResponse(
            accepted=True,
            modelVersion=state.modelVersion,
            round=state.round,
            globalModel=compact,
            message="Update accepted and aggregated.",
            aggregationApplied=True,
            protocol=protocol,
        )


@app.get("/federated/model/latest", response_model=LatestModelResponse)
def latest_model() -> LatestModelResponse:
    with lock:
        return LatestModelResponse(
            modelVersion=state.modelVersion,
            round=state.round,
            globalModel=_compact_model(state.globalModel),
        )


@app.get("/monitor/metrics")
def monitor_metrics() -> dict[str, Any]:
    with lock:
        recent = state.history[-20:]
        return {
            "modelVersion": state.modelVersion,
            "round": state.round,
            "totalUpdates": state.totalUpdates,
            "uniqueDevices": len(state.uniqueDevices),
            "contexts": len(state.globalModel),
            "recentRounds": recent,
            "secureQueueSize": len(pending_secure_updates),
            "secureBatchMinClients": SECURE_BATCH_MIN_CLIENTS,
            "authRequired": AUTH_REQUIRED,
            "configuredAuthClients": len(client_keys),
            "supportedProtocols": list(SUPPORTED_PROTOCOLS),
        }


@app.post("/simulate/clients/{count}")
def simulate_clients(count: int = 10) -> dict[str, Any]:
    count = max(1, min(count, 100))
    vocab = [
        "hello",
        "how",
        "are",
        "you",
        "meeting",
        "today",
        "project",
        "privacy",
        "model",
        "federated",
        "please",
        "thanks",
        "review",
        "good",
        "great",
    ]

    accepted = 0
    with lock:
        for idx in range(count):
            prev = random.choice(vocab)
            next_candidates = random.sample(vocab, k=4)
            update = {
                prev: {
                    next_candidates[0]: random.uniform(0.3, 1.0),
                    next_candidates[1]: random.uniform(0.2, 0.9),
                    next_candidates[2]: random.uniform(0.1, 0.7),
                    next_candidates[3]: random.uniform(0.1, 0.5),
                }
            }
            _merge_with_fedavg(update, samples=random.randint(20, 200))
            state.totalUpdates += 1
            state.round += 1
            state.modelVersion += 1
            device_id = f"sim-device-{idx + 1}"
            if device_id not in state.uniqueDevices:
                state.uniqueDevices.append(device_id)
            accepted += 1

        _save_state()

    return {
        "accepted": accepted,
        "modelVersion": state.modelVersion,
        "round": state.round,
        "contexts": len(state.globalModel),
    }
