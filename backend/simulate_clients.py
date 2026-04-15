from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import random
import time
from typing import Any
from uuid import uuid4

import requests


VOCAB = [
    "hello",
    "how",
    "are",
    "you",
    "meeting",
    "today",
    "privacy",
    "federated",
    "keyboard",
    "model",
    "thanks",
    "please",
]


def random_update() -> dict[str, dict[str, float]]:
    prev = random.choice(VOCAB)
    words = random.sample(VOCAB, k=4)
    return {
        prev: {
            words[0]: round(random.uniform(0.3, 1.0), 3),
            words[1]: round(random.uniform(0.2, 0.8), 3),
            words[2]: round(random.uniform(0.1, 0.6), 3),
            words[3]: round(random.uniform(0.05, 0.5), 3),
        }
    }


def _signed_headers(body_bytes: bytes, key_id: str, key_secret: str) -> dict[str, str]:
    timestamp = str(int(time.time()))
    nonce = uuid4().hex
    body_hash = hashlib.sha256(body_bytes).hexdigest()
    message = f"{timestamp}\n{nonce}\n{body_hash}".encode("utf-8")
    signature = base64.b64encode(hmac.new(key_secret.encode("utf-8"), message, hashlib.sha256).digest()).decode("ascii")
    return {
        "X-FL-Key-Id": key_id,
        "X-FL-Timestamp": timestamp,
        "X-FL-Nonce": nonce,
        "X-FL-Signature": signature,
    }


def run(
    base_url: str,
    clients: int,
    protocol: str,
    key_id: str,
    key_secret: str,
    use_auth: bool,
) -> dict[str, Any]:
    model_version = 1
    round_id = 0
    ok = 0
    queued = 0

    for i in range(clients):
        payload = {
            "deviceId": f"client-{i + 1}",
            "modelVersion": model_version,
            "round": round_id,
            "samples": random.randint(30, 160),
            "aggregationProtocol": protocol,
            "update": random_update(),
            "differentialPrivacy": bool(random.choice([False, False, True])),
            "clientMetadata": {
                "platform": "android-sim",
                "protocol": protocol,
            },
        }

        headers = {}
        body_bytes = requests.models.complexjson.dumps(payload).encode("utf-8")
        if use_auth:
            headers = _signed_headers(body_bytes, key_id=key_id, key_secret=key_secret)

        response = requests.post(
            f"{base_url.rstrip('/')}/federated/round/update",
            data=body_bytes,
            headers={"Content-Type": "application/json", **headers},
            timeout=20,
        )
        response.raise_for_status()
        body = response.json()
        if body.get("accepted"):
            ok += 1
            if body.get("aggregationApplied") is False:
                queued += 1
        model_version = int(body.get("modelVersion", model_version))
        round_id = int(body.get("round", round_id))

    metrics = requests.get(f"{base_url.rstrip('/')}/monitor/metrics", timeout=20)
    metrics.raise_for_status()
    return {
        "clients": clients,
        "accepted": ok,
        "queued_secure": queued,
        "protocol": protocol,
        "auth": use_auth,
        "metrics": metrics.json(),
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Simulate many FL clients posting keyboard model updates.")
    parser.add_argument("--base-url", default="http://127.0.0.1:8000")
    parser.add_argument("--clients", type=int, default=10)
    parser.add_argument("--protocol", default="stream_fedavg_v1", choices=["stream_fedavg_v1", "secure_batch_v1"])
    parser.add_argument("--auth", action="store_true", help="Sign requests using HMAC headers.")
    parser.add_argument("--key-id", default="demo-client")
    parser.add_argument("--key-secret", default="demo-secret")
    args = parser.parse_args()

    result = run(
        base_url=args.base_url,
        clients=max(1, args.clients),
        protocol=args.protocol,
        key_id=args.key_id,
        key_secret=args.key_secret,
        use_auth=bool(args.auth),
    )
    print(result)
