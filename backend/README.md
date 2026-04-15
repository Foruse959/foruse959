# Privacy Keyboard FL Aggregator

FastAPI service that receives on-device keyboard model updates, aggregates with a streaming FedAvg-style blend, and returns a fresh global model.

## Supported aggregation protocols

- `stream_fedavg_v1`: immediate update aggregation (faster feedback)
- `secure_batch_v1`: queue updates and aggregate only when at least `k` clients arrive (k-anonymized batching)

Configure secure-batch minimum clients with:

```bash
set FL_SECURE_BATCH_MIN_CLIENTS=3
```

## Signed auth (HMAC)

When enabled, each request must include:

- `X-FL-Key-Id`
- `X-FL-Timestamp` (epoch seconds)
- `X-FL-Nonce`
- `X-FL-Signature`

Signature payload format:

`timestamp + "\\n" + nonce + "\\n" + sha256(body)`

Signature algorithm:

`Base64(HMAC_SHA256(secret, payload))`

Environment variables:

```bash
set FL_AUTH_REQUIRED=true
set FL_AUTH_WINDOW_SECONDS=300
set FL_CLIENT_KEYS_JSON={"demo-client":"demo-secret"}
```

Optional simpler key pair env:

```bash
set FL_KEY_ID=demo-client
set FL_KEY_SECRET=demo-secret
```

If no auth env vars are set, backend keeps a local-dev default key:

- key id: `demo-client`
- secret: `demo-secret`

## Quick Start (5 steps)

You can run this from any terminal on your PC:
- normal Windows PowerShell terminal,
- VS Code terminal,
- Android Studio terminal.

### 1. Go to backend folder

```bash
cd C:/Users/acer/projects/privacy-keyboard-fl/backend
```

### 2. Create virtual environment

```bash
python -m venv .venv
```

### 3. Install dependencies

Option A (activate first):

```bash
.\.venv\Scripts\Activate.ps1
pip install -r requirements.txt
```

Option B (no activate needed, recommended if activate script is blocked):

```bash
.venv/Scripts/python.exe -m pip install -r requirements.txt
```

### 4. Start backend server

```bash
.venv/Scripts/python.exe -m uvicorn main:app --host 0.0.0.0 --port 8000 --reload
```

### 5. Connect app to backend

In the Android app dashboard field "Aggregation server URL":
- Android emulator: `http://10.0.2.2:8000/`
- Real phone on same Wi-Fi as PC: `http://YOUR_PC_IP:8000/`

Find your PC IP with:

```bash
ipconfig
```

Use the IPv4 address of your active network adapter.

## What does sync interval mean in app?

The app now uses **minutes** for periodic federated sync.

Examples:
- `60` = about every 1 hour
- `480` = about every 8 hours

Minimum supported periodic interval is `15` minutes (WorkManager constraint).

Important:
- It does not guarantee exact-to-the-minute execution.
- Android may delay the job depending on battery/network policies.
- If "charging + Wi-Fi only" is enabled, sync runs only when both conditions are true.
- If "Auto sync while typing" is enabled, a one-time sync can also be queued every N committed words.
- "Sync now" triggers an immediate one-time update attempt.

## Verify backend is running

Open in browser:

`http://127.0.0.1:8000/health`

You should see JSON with `ok: true`.

## Original run commands

```bash
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r requirements.txt
uvicorn main:app --host 0.0.0.0 --port 8000 --reload
```

## Endpoints

- `GET /health`
- `POST /federated/round/update`
- `GET /federated/model/latest`
- `GET /monitor/metrics`
- `POST /simulate/clients/{count}`

## Simulate 10 clients

```bash
python simulate_clients.py --base-url http://127.0.0.1:8000 --clients 10
```

Simulate secure-batch + signed auth:

```bash
python simulate_clients.py --base-url http://127.0.0.1:8000 --clients 10 --protocol secure_batch_v1 --auth --key-id demo-client --key-secret demo-secret
```

State is persisted in `backend/state/model_state.json`.
