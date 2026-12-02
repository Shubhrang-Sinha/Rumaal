# Rumaal (रूमाल) — Concurrency-Safe Live Movie Ticket Booking Platform

[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.4.1-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![Java](https://img.shields.io/badge/Java-21-orange.svg)](https://www.oracle.com/java/)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-blue.svg)](https://www.postgresql.org/)
[![React](https://img.shields.io/badge/React-19-61dafb.svg)](https://react.dev/)
[![Vite](https://img.shields.io/badge/Vite-8.0-646cff.svg)](https://vitejs.dev/)
[![Flyway](https://img.shields.io/badge/Flyway-Migrations-red.svg)](https://flywaydb.org/)
[![TMDB](https://img.shields.io/badge/TMDB-Live%20Sync-01d277.svg)](https://www.themoviedb.org/)

> *In India, placing your **rumaal** (handkerchief) on a seat means it's indisputably reserved. **Rumaal** brings that same definitive, instant reservation guarantee to digital cinema ticketing — completely eliminating race conditions, double-bookings, and checkout surprises.*

---

## Overview

**Rumaal** is a production-grade, full-stack movie ticketing platform built from the ground up to solve the hardest problem in ticketing: **concurrency-safe seat inventory under extreme flash-sale load**.

Seat selection uses authenticated WebSocket requests to acquire five-minute holds in PostgreSQL. The database serializes competing requests for the same show, and checkout converts active holds into a booking in one transaction. Users can hold up to ten seats across shows. Deselecting or expiry frees the seats, and holds survive a socket disconnect until their expiry.

The system is paired with real-time theatrical synchronization via **The Movie Database (TMDB) API**, pulling live in-theatre releases, authentic cast & crew, posters, and generating conflict-free show schedules across screens.

---

## Key Features

### 1. Concurrency-Safe Booking Engine
- **Five-Minute Seat Holds**: Selecting seats while signed in reserves them in PostgreSQL for five minutes. The seat map receives availability changes over WebSocket.
- **Per-Show Seat Ledger (`show_seats`)**: Every show maps its screen seats into an inventory table with status tracking (`AVAILABLE`, `HOLD`, `BOOKED`) and hold ownership and expiry.
- **Pessimistic Write Locks**: Hold updates and checkout lock the show and user rows in a consistent order. Checkout also locks the selected inventory rows before converting them to booked seats.
- **Database-Enforced Uniqueness**: `UNIQUE(show_id, seat_id)` constraint ensures the database itself is the ultimate arbiter against double bookings.
- **Idempotency Key Tracking**: Reusing or retrying booking requests with the same `Idempotency-Key` (header or payload) safely retrieves the original confirmed reservation without duplicate charges or orphaned seats.
- **Seat Release on Cancellation**: Cancelling a booking instantly reverts seat statuses in `show_seats` back to `AVAILABLE`.

### 2. Live TMDB Theatrical Synchronization
- **Real-Time Now-Playing Feed**: Synchronizes movies currently running in theatres worldwide (defaults to Indian theatrical releases `region=IN`, supports Hollywood/global releases).
- **Automated One-Time Startup Seed**: When `APP_TMDB_API_KEY` is configured on an empty database, first startup seeds the venues, pulls live now-playing movies from TMDB, and schedules their shows once (without mixing in demo movies). Subsequent restarts preserve the seeded catalog without re-pulling.
- **Show Scheduling**: Initial seeding and manual TMDB syncs allocate free slots over seven days on screens with seats. Existing shows keep their times and bookings, including old shows that already overlap.
- **Duplicate Prevention**: Tracks TMDB IDs via database column `tmdb_id BIGINT UNIQUE` with seamless fallback to normalized title matching.
- **Finite Network Timeouts**: Outbound HTTP requests use `SimpleClientHttpRequestFactory` with strict 10-second connection and 15-second read deadlines.

### 3. Production Security & Data Isolation
- **Authentication**: Stateless JWT access tokens with BCrypt-12 password hashing.
- **Strict Principal Ownership Checks**:
  - `/api/ws/seats?showId={showId}` and `PUT /api/bookings/show/{showId}/holds`: Bind five-minute holds to the authenticated user; a user can replace only their own holds.
  - `POST /api/bookings`: Requires active holds and derives the booking user ID from the authenticated principal (ignoring spoofed payload IDs).
  - `GET /api/bookings/{id}`, `GET /api/bookings/user/{userId}`, and `PUT /api/bookings/{id}/cancel`: Rejects unauthorized access with HTTP 403 `AccessDeniedException` unless the requester owns the record or holds the `ADMIN` role.
- **Sensitive Field Sanitization**: Sensitive user attributes (`password`, `phone`, `role`) are protected via Jackson serialization controls and never exposed in booking payloads.
- **RFC 7807 Problem Details**: Structured error formats with canonical machine-readable URI types and clear diagnostic messages.

### 4. Modern React 19 Frontend Experience
- **Cinematic Dark Theme**: Responsive glassmorphism UI styled with Tailwind-grade CSS variables and smooth transitions.
- **Interactive Multi-Filter System**: Filter by search terms, languages, and genres with tokenized multi-genre parsing.
- **Live Seat Matrix**: Interactive theater layout supporting Regular, Premium, and VIP seat tiers with live occupied/available state tracking.
- **Digital Boarding Pass & QR Pass**: Scannable ticket passes generated dynamically for cinema turnstile check-in.
- **Transparent Payment Sandbox**: Clear test-mode simulation indicating zero real payment processing or raw credential collection.

---

## Architecture & Concurrency Model

```mermaid
sequenceDiagram
    autonumber
    actor User1 as User A (Browser)
    actor User2 as User B (Browser)
    participant API as Rumaal API (Spring Boot)
    participant DB as PostgreSQL (BMS Database)

    Note over User1,User2: Both select seat 42 for show 10
    User1->>API: WebSocket UPDATE_HOLDS [42]
    User2->>API: WebSocket UPDATE_HOLDS [42]
    API->>DB: Lock show, check availability, and commit hold for User 1
    API-->>User1: HOLDS_UPDATED with expiration
    API-->>User2: ERROR 409 and updated availability
    User1->>API: POST /api/bookings with seat 42 and idempotency key
    API->>DB: Lock seat, verify hold owner and expiry, and commit booking
    API-->>User1: HTTP 201 Created

```

---

## Database Schema

```mermaid
erDiagram
    USERS ||--o{ BOOKINGS : places
    THEATERS ||--o{ SCREENS : contains
    SCREENS ||--o{ SEATS : has
    MOVIES ||--o{ SHOWS : schedules
    SCREENS ||--o{ SHOWS : hosts
    SHOWS ||--o{ SHOW_SEATS : tracks
    SEATS ||--o{ SHOW_SEATS : provides
    USERS |o--o{ SHOW_SEATS : holds
    SHOWS ||--o{ BOOKINGS : reserves
    BOOKINGS ||--o{ BOOKING_SEATS : includes
    SEATS ||--o{ BOOKING_SEATS : references

    USERS {
        bigint id PK
        varchar name
        varchar email UK
        varchar password
        varchar role
    }

    MOVIES {
        bigint id PK
        bigint tmdb_id UK
        varchar title
        varchar genre
        varchar language
        double rating
        date release_date
    }

    SHOWS {
        bigint id PK
        bigint movie_id FK
        bigint screen_id FK
        date show_date
        time start_time
        time end_time
        double ticket_price
    }

    SHOW_SEATS {
        bigint id PK
        bigint show_id FK
        bigint seat_id FK
        bigint held_by_user_id FK
        timestamptz hold_expires_at
        varchar status "AVAILABLE | HOLD | BOOKED"
    }

    BOOKINGS {
        bigint id PK
        uuid idempotency_key UK
        bigint user_id FK
        bigint show_id FK
        varchar status "CONFIRMED | CANCELLED"
        numeric total_price
    }
```

---

## REST API Reference

Base path: `/api` (or versioned `/api/v1`). Interactive Swagger UI documentation is available at `http://localhost:8080/swagger-ui/index.html`.

### Authentication & Users
| Method | Endpoint | Access | Description |
|---|---|---|---|
| `POST` | `/api/users/register` | Public | Register a new user (`name`, `email`, `password` ≥ 8 chars) |
| `POST` | `/api/users/login` | Public | Authenticate user credentials and receive JWT access token |
| `GET` | `/api/users/{id}` | Admin / Self | Retrieve user profile (never leaks password or sensitive fields) |

### Movies & Live Theatrical Catalog
| Method | Endpoint | Access | Description |
|---|---|---|---|
| `GET` | `/api/movies` | Public | Paginated list of movies (sorted by latest release date) |
| `GET` | `/api/movies/{id}` | Public | Movie details by ID |
| `GET` | `/api/movies/search?title=` | Public | Search titles using PostgreSQL trigram fuzzy matching |
| `GET` | `/api/movies/genre/{genre}` | Public | Filter movies by genre |
| `GET` | `/api/movies/language/{lang}` | Public | Filter movies by audio language |
| `POST` | `/api/movies/sync-tmdb` | Authenticated | Trigger synchronization of now-playing theatrical releases from TMDB |
| `GET` | `/api/movies/tmdb-status` | Public | Check if backend TMDB API integration is active |

### Theaters, Screens & Shows
| Method | Endpoint | Access | Description |
|---|---|---|---|
| `GET` | `/api/theaters` | Public | List theaters (filter by `/city/{cityId}`) |
| `GET` | `/api/shows` | Public | List scheduled shows |
| `GET` | `/api/shows/movie/{movieId}` | Public | Showtimes and theater groupings for a movie |
| `GET` | `/api/seats/screen/{screenId}`| Public | Physical screen seat layout and tiers |

### Bookings (Concurrency-Safe)

Connect to `/api/ws/seats?showId={showId}` to receive `SEAT_AVAILABILITY` messages. Send `{"type":"AUTH","token":"<JWT>"}` and wait for `AUTHENTICATED` before sending `{"type":"UPDATE_HOLDS","requestId":"1","seatIds":[42]}`. The supplied list replaces the user's holds on that show. An empty list releases them. The server replies with `HOLDS_UPDATED` or `ERROR` using the same request ID.

Each backend refreshes availability for subscribed shows about once a second. Clients receive changes made through any backend that shares the database.

| Method | Endpoint | Access | Description |
|---|---|---|---|
| `GET` | `/api/bookings/show/{showId}/available-seats` | Public | Available seats for a given show |
| `PUT` | `/api/bookings/show/{showId}/holds` | Authenticated | Replace temporary seat holds (five-minute TTL) |
| `POST` | `/api/bookings` | Authenticated | Confirm a booking for currently held seats (`Idempotency-Key` supported) |
| `GET` | `/api/bookings/{id}` | Authenticated (Owner/Admin) | Retrieve e-ticket booking pass |
| `GET` | `/api/bookings/user/{userId}` | Authenticated (Owner/Admin) | Paginated history of reservations for current user |
| `PUT` | `/api/bookings/{id}/cancel` | Authenticated (Owner/Admin) | Cancel reservation and release seats back to inventory |

---

## Quick Start

### 🚀 1-Click Launch with Docker Compose (Recommended)

To run the entire platform (PostgreSQL database, Spring Boot backend, and React 19 frontend with Nginx reverse proxy) in containers:

```bash
# Clone repository
git clone https://github.com/Shubhrang-Sinha/rumaal.git
cd rumaal

# (Optional) Copy environment template
cp .env.example .env

# Start all services
docker compose up --build
```

Compose seeds the database once on first startup with five theaters and 25 seats per screen, then pulls live now-playing movies and shows from TMDB when `APP_TMDB_API_KEY` is configured (falling back to the 20 demo movies if no TMDB key is set). Subsequent restarts skip re-seeding and preserve existing bookings.

Set `APP_DEMO_SEED_ENABLED=false` to skip the demo-movie fallback when no TMDB key is set. Movie posters use external image URLs.

Services will be accessible at:
- **Frontend SPA**: [http://localhost:5173](http://localhost:5173)
- **Backend API & Swagger UI**: [http://localhost:8080/swagger-ui/index.html](http://localhost:8080/swagger-ui/index.html)
- **Actuator Health Check**: [http://localhost:8080/actuator/health](http://localhost:8080/actuator/health)
- **PostgreSQL DB**: `localhost:5432` (`BMS`)

To run in the background or stop:
```bash
# Run detached in background
docker compose up --build -d

# Stop all services and containers
docker compose down
```

---

### Manual / Local Development Setup

#### Prerequisites
- **Java**: OpenJDK 21 or higher
- **Build Tool**: Apache Maven 3.9+ (or included `./mvnw`)
- **Database**: PostgreSQL 15+ (or Docker)
- **Node.js**: 22.12 or newer, or 20.19+ on the 20.x line, with npm

---

### 1. Database Setup
Start PostgreSQL locally or using Docker:

```bash
# Using Docker
docker run -d --name rumaal-postgres \
  -e POSTGRES_DB=BMS \
  -e POSTGRES_USER=postgres \
  -e POSTGRES_PASSWORD=123 \
  -p 5432:5432 \
  postgres:16-alpine
```

---

### 2. Backend Configuration & Startup

Configure your database and secrets in `src/main/resources/application.properties` or via environment variables:

```properties
# Database
spring.datasource.url=jdbc:postgresql://localhost:5432/BMS
spring.datasource.username=postgres
spring.datasource.password=123

# Security (Set 64+ char random secret in production)
app.jwt.secret=c3VwZXItc2VjdXJlLWJvb2steW91ci1zaG93LWp3dC1rZXktZm9yLXRlc3RpbmctcHVycG9zZXMtb25seQ==
app.jwt.expiration-ms=604800000

# TMDB Real-Time Synchronization (Optional for live in-theatre releases)
app.tmdb.api-key=YOUR_TMDB_API_READ_TOKEN_OR_V3_KEY
app.tmdb.region=IN
```

Run database migrations and launch the backend with demo fixtures:

```bash
# Windows
$env:APP_DEMO_SEED_ENABLED = "true"
.\mvnw.cmd spring-boot:run

# Linux / macOS
APP_DEMO_SEED_ENABLED=true bash ./mvnw spring-boot:run
```

The Spring Boot backend will start on **`http://localhost:8080`**.
Flyway applies pending migrations on startup, including `V4__persistent_seat_holds.sql`.

---

### 3. Frontend Setup & Startup

```bash
cd frontend
npm install
npm run dev
```

The client application will start at **`http://localhost:5173`**.

### Verify the Demo Seed

Run the seed regression test against a local PostgreSQL test database. The test creates and drops an isolated schema. The database user needs permission to create schemas and install the extensions required by Flyway.

```bash
RUMAAL_TEST_POSTGRES_URL=jdbc:postgresql://localhost:5432/rumaal_test \
RUMAAL_TEST_POSTGRES_USER=postgres \
RUMAAL_TEST_POSTGRES_PASSWORD=123 \
bash ./mvnw -Dtest=ShowSchedulePostgresTest test
```

### Verify the API and Browser Features

Start the backend on port 8080 with `APP_DEMO_SEED_ENABLED=true` and a dedicated PostgreSQL test database. The tests use the real API and create test accounts and booking history.

```bash
cd frontend
npm ci
npx playwright install chromium
npm run test:features
```

Playwright starts Vite at `http://localhost:5173`. Use `npm run test:features -- --project=api` to run the HTTP integration tests without a browser. The Chromium tests cover signup, checkout, ticket history, cancellation, and recovery when another customer books the selected seat.

---

## Concurrency Verification Test

Rumaal includes an automated high-contention test verifying that simultaneous requests for the same seat cannot cause duplicate bookings:

```bash
# Run isolated concurrency integration test
.\mvnw.cmd test -Dtest=BookingConcurrencyTest
```

**How it works**:
1. Spawns two concurrent threads targeting the exact same `(show_id, seat_id)`.
2. Asserts that exactly **one** thread receives HTTP 201 (`CONFIRMED`).
3. Asserts that the competing thread fails with HTTP 409 (`SeatAlreadyBookedException`).
4. Verifies database state contains exactly 1 booking row for the seat.

---

## Configuration Reference

| Environment Variable | Default Value | Description |
|---|---|---|
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/BMS` | PostgreSQL JDBC connection URL |
| `SPRING_DATASOURCE_USERNAME` | `postgres` | Database username |
| `SPRING_DATASOURCE_PASSWORD` | `123` | Database password |
| `APP_JWT_SECRET` | *Dev default* | 256-bit secret key for signing JWTs |
| `APP_JWT_EXPIRATION_MS` | `604800000` (7 Days) | Token expiration duration in milliseconds |
| `APP_DEMO_SEED_ENABLED` | `true` in Compose, `false` in standalone Spring Boot | Insert the local demo catalog and cinema fixtures after migration |
| `APP_TMDB_API_KEY` | *(Empty)* | TMDB Read Access Token or v3 API Key |
| `APP_TMDB_REGION` | `IN` | Theatrical region code for now-playing sync (`IN`, `US`, `GB`) |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173` | Permitted browser frontend origins |

---

## Docker Deployment

Build and run Rumaal as a container:

```bash
# Build Docker image
docker build -t rumaal:latest .

# Run container connected to host database
docker run -p 8080:8080 \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://host.docker.internal:5432/BMS \
  -e SPRING_DATASOURCE_USERNAME=postgres \
  -e SPRING_DATASOURCE_PASSWORD=123 \
  -e APP_JWT_SECRET=production_secret_key_minimum_32_bytes_long \
  -e APP_TMDB_API_KEY=your_tmdb_key \
  rumaal:latest
```

---

## License

Distributed under the MIT License. See `LICENSE` for more information.
