# Privacy-Preserving Mobile Keyboard Suggestion

Android keyboard app + FastAPI federated aggregator based on your project brief.

## PDF Coverage Checklist

### Mobile client (Android)
- [x] Custom keyboard extension (IME) with real-time suggestion strip.
- [x] Local training on-device from typed transitions (no raw text upload).
- [x] Feedback UI (thumbs up/down) to refine local ranking.
- [x] Privacy dashboard with federated toggle, local-only policy messaging, and DP toggle.
- [x] Automatic periodic federated sync.
- [x] Manual immediate sync button.
- [x] Charging + Wi-Fi sync constraint option.
- [x] Exportable report for rounds and quality metrics.
- [x] Keyboard appearance customization (theme + custom image overlay).

### Aggregation backend
- [x] FastAPI aggregation service.
- [x] FedAvg-style model update merge.
- [x] Model version + round tracking.
- [x] Monitoring endpoint with update counters and recent rounds.
- [x] Multi-client simulator for validation demos.

### Risks and mitigations from PDF
- [x] Communication/battery mitigation via periodic background sync and charging+Wi-Fi mode.
- [x] Privacy leakage mitigation option via differential-privacy noise.
- [x] Adoption/permission mitigation via explicit dashboard controls and opt-in flow.

### Practical limits (transparent)
- Runtime Android launcher icon replacement is not supported for normal apps without alternate packaged icons and launcher support.
- Implemented instead: custom in-app app-image and custom keyboard background image.
- Secure aggregation protocol and enterprise-grade auth are not fully implemented in this prototype.

## What is built

### Android app (`app/`)
- Custom IME keyboard (`InputMethodService`) with a real-time suggestion strip.
- On-device next-word learning using local bigram model (`Room` DB).
- User feedback loop (thumbs up/down) to improve local ranking.
- Punctuation-aware context extraction so suggestions can continue around punctuation patterns.
- Keyboard style customization:
  - preset themes (Ocean / Sunset / Mint),
  - custom overlay image behind keys (letters remain visible).
- Custom app image in dashboard (branding preview).
- Privacy dashboard:
  - enable/disable federated training,
  - automatic periodic sync toggle,
  - sync interval in minutes (min 15),
  - auto sync while typing in batches (N committed words),
  - aggregation protocol selection (stream FedAvg or secure batch),
  - signed auth configuration (key id + secret),
  - train only on-device policy,
  - charging + Wi-Fi constraints,
  - optional differential privacy noise.
- Periodic background federated sync via `WorkManager`.
- Exportable privacy/training report from app UI.

### Aggregation backend (`backend/`)
- FastAPI server for model update ingestion.
- Streaming FedAvg-style aggregation.
- Secure-batch aggregation protocol (`secure_batch_v1`) with k-client queue threshold.
- Optional HMAC signed request authentication.
- Global model versioning and round tracking.
- Monitoring endpoint with round/client/update metrics.
- Multi-client simulation endpoint/script for demo/testing.

## Architecture

```mermaid
flowchart LR
    A[Android Keyboard IME] --> B[Local Suggestion Learner\nRoom bigram store]
    B --> C[FL Update Builder]
    C -->|weights only, no raw text| D[FastAPI Aggregator]
    D --> E[Global Model]
    E -->|model weights| A
```

## Android Studio setup

Prerequisites:

- Android Studio with embedded JDK 17 (or newer).
- Android SDK Platform 34 installed.
- If building from terminal, use Java 17+ (Java 8 will fail Gradle plugin resolution).

1. Clone and open `privacy-keyboard-fl` in Android Studio.
2. Let Gradle sync complete.
3. Build and run on an Android device/emulator.
4. In app dashboard:
   - tap **Open keyboard settings** and enable **Private Keyboard FL**,
   - tap **Choose keyboard** and switch to it.

You can run the keyboard app without backend for local typing/suggestions.
Backend is only required for federated sync endpoints.

## Backend setup

See `backend/README.md`.

## Demo flow (matches your checklist)

1. Type with the keyboard and observe real-time suggestions.
2. Use thumbs up/down feedback on accepted suggestions.
3. Enable federated training and tap **Sync now**.
4. On backend, check `/monitor/metrics` for update count and rounds.
5. Simulate 10+ devices with:

```bash
python backend/simulate_clients.py --base-url http://127.0.0.1:8000 --clients 10
```

## Privacy guarantees in this implementation

- No raw typed text is uploaded by the client sync worker.
- Client sends only compact model updates (word-transition weights).
- Differential privacy noise can be applied before upload.
- User controls opt-in settings from dashboard.

## Federated sync behavior

- **Sync now**:
  - queues one immediate update attempt.
  - useful for demos and quick testing.

- **Automatic periodic sync**:
  - runs in background at configured interval (minutes).
  - minimum periodic interval is 15 minutes due WorkManager.
  - execution time is approximate, not exact.

- **Auto sync while typing (batched)**:
  - optional one-shot sync when committed-word counter reaches configured threshold.
  - helps collect updates faster in tests.
  - recommended to keep threshold reasonably high to avoid battery/network overuse.

- **Aggregation protocol**:
  - `stream_fedavg_v1`: each accepted update is merged immediately.
  - `secure_batch_v1`: updates are queued and merged only when enough clients arrive.

- **Signed auth (optional but recommended)**:
  - app can sign requests with HMAC headers.
  - backend verifies timestamp + nonce + body hash signature.
  - protects endpoint from unauthorized update injection.

- **Charging + Wi-Fi only**:
  - periodic sync waits for both conditions.
  - reduces battery drain and metered data usage.

## Known limitations

- The local model is a lightweight n-gram learner, not a deep neural LM.
- Aggregation is a practical streaming FedAvg approximation for prototyping.
- Launcher icon cannot be freely replaced at runtime by arbitrary user images on stock Android app model.
- For production: add secure aggregation, auth, encryption pinning, and robust model validation.
