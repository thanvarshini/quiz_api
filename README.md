# SRM Quiz Leaderboard Aggregator

A standalone Java application that polls a quiz event API, aggregates participant scores with deduplication, builds a ranked leaderboard, and submits the final result back to the server.

---

## Overview

This tool is designed for the **Vidal Health TPA SRM Quiz Task**. It repeatedly polls a quiz messages endpoint over a configurable number of rounds, tracks scores per participant (ignoring duplicate events), then POSTs the final leaderboard to a submission endpoint.

---

## Requirements

- **Java 11+** (uses `java.net.http.HttpClient`, introduced in Java 11)
- No external dependencies — pure standard library

---

## Configuration

All configuration is via constants at the top of `Main.java`:

| Constant | Default | Description |
|---|---|---|
| `BASE_URL` | `https://devapigw.vidalhealthtpa.com/srm-quiz-task` | Base API URL |
| `REG_NO` | `RA2311003020045` | Your registration number |
| `TOTAL_POLLS` | `10` | Number of polling iterations |
| `DELAY_MS` | `5000` | Delay between polls (milliseconds) |
| `SUBMIT_MAX_RETRIES` | `2` | Max retry attempts on submission failure |
| `SUBMIT_RETRY_DELAY_MS` | `2000` | Delay between submission retries (milliseconds) |

---

## How It Works

### 1. Polling
The app sends `GET` requests to:
```
{BASE_URL}/quiz/messages?regNo={REG_NO}&poll={index}
```
for `poll` values `0` through `TOTAL_POLLS - 1`, with a `DELAY_MS` pause between each call.

### 2. Parsing
Each response is expected to contain a JSON `events` array. Each event has three fields:

```json
{
  "roundId": "round-1",
  "participant": "Alice",
  "score": 42
}
```

The parser handles any field ordering within each event object.

### 3. Deduplication
Events are deduplicated using a composite key of `roundId + participant`. If the same participant's score for the same round appears in multiple polls, it is counted only once.

### 4. Leaderboard
After all polls complete, participants are ranked by **total score descending**. Ties are broken alphabetically by participant name.

### 5. Submission
The leaderboard is submitted via `POST` to:
```
{BASE_URL}/quiz/submit
```

Request body:
```json
{
  "regNo": "RA2311003020045",
  "leaderboard": [
    { "participant": "Alice", "totalScore": 150 },
    { "participant": "Bob",   "totalScore": 120 }
  ]
}
```

Submission is retried up to `SUBMIT_MAX_RETRIES` times on non-2xx responses.

---

## Running

### Compile
```bash
javac Main.java
```

### Run
```bash
java Main
```

### Expected Output
```
Polling index 0 ...
  -> events received: 5 (new: 5, duplicates ignored: 0)
Polling index 1 ...
  -> events received: 5 (new: 3, duplicates ignored: 2)
...

=========== LEADERBOARD ===========
1. Alice                150
2. Bob                  120
3. Charlie              95
===================================
Total Score: 365

Submitting leaderboard...
POST attempt 1 of 3 ...
  -> received status 200

=========== SUBMISSION RESULT ===========
Status code : 200
Response body:
{"isCorrect":true, ...}
=========================================
Submission acknowledged as correct.
```

---

## Error Handling

- **Poll failures** — logged to `stderr`; polling continues to the next index.
- **Submission failures** — retried up to `SUBMIT_MAX_RETRIES` times with a delay.
- **Malformed events** — skipped silently if `roundId`, `participant`, or `score` cannot be parsed.
- A warning is printed if the submission response does not contain `"isCorrect": true`.

---

## Project Structure

```
.
└── Main.java       # Single-file application
```

### Key Inner Classes

| Class | Purpose |
|---|---|
| `Event` | Holds a single parsed quiz event |
| `LeaderboardEntry` | Holds a participant and their aggregated total score |
| `ApiResponse` | Wraps HTTP status code and response body |

---

## Customization

To use this for a different registration number or endpoint, update the constants at the top of `Main.java`:

```java
private static final String REG_NO = "YOUR_REG_NO_HERE";
private static final String BASE_URL = "https://your-api-base-url.com/path";
```
