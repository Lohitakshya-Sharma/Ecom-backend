# E-Commerce Inventory & Order Management API

![CI Build & Test](https://github.com/Lohitakshya-Sharma/-Ecom-backend/actions/workflows/ci.yml/badge.svg)

A production-oriented Spring Boot REST API for managing product catalogs, concurrency-safe inventory, idempotent multi-item orders, and stateless JWT role-based access control backed by PostgreSQL 17, Flyway migrations, Testcontainers integration tests, and GitHub Actions CI.

## Tech Stack

- **Language & Framework:** Java 17, Spring Boot 4.1.1 (Spring Web MVC, Spring Security, Spring Data JPA, Spring Validation, Spring Actuator, Spring Retry)
- **Authentication:** Stateless JWT (`JJWT 0.12.6`) with BCrypt password hashing and Role-Based Access Control (`ADMIN`, `CUSTOMER`)
- **Database & Migrations:** PostgreSQL 17, Flyway (`V1`–`V5` versioned SQL migrations)
- **Mapping & API Docs:** MapStruct 1.6.3, Springdoc OpenAPI / Swagger UI (with Bearer JWT support)
- **Testing:** JUnit 5, Mockito, MockMvc + Spring Security Test, Testcontainers (`postgres:17-alpine`)
- **DevOps & CI:** Docker, Multi-stage Dockerfile, Docker Compose with healthchecks, GitHub Actions

## Key Engineering Highlights

- **Stateless JWT Authentication & RBAC:** BCrypt-hashed credentials with signed Bearer tokens separating `ADMIN` catalog/order administration from `CUSTOMER` order creation, personal order history (`/api/v1/orders/my`), and strict per-user order ownership checks.
- **Zero-Oversell Concurrency Control:** Uses JPA `@Version` optimistic locking on both `Inventory` and `Order` entities combined with jittered `@Retryable` backoff (`maxAttempts = 5`) and PostgreSQL `CHECK (stock >= 0)` constraints.
- **Idempotent Order Creation:** Supports an optional `Idempotency-Key` header on `POST /api/v1/orders` backed by PostgreSQL unique constraints and SHA-256 request payload hashing—safely returning the original `201 Created` order on retries without double-deducting stock, while rejecting payload mismatches with `409 Conflict`.
- **Separated Metadata & Stock Updates:** `PUT /api/v1/products/{id}` updates catalog metadata only, while `PATCH /api/v1/products/{id}/stock` applies atomic delta adjustments—preventing stale admin forms from overwriting concurrent sales.
- **Order State Race Protection:** Optimistic locking on `Order` prevents concurrent `confirm` and `cancel` requests from corrupting state or double-restoring inventory.
- **SQL-Level Pagination:** `GET /api/v1/orders` and `GET /api/v1/orders/my` paginate order IDs in SQL first before batch-fetching items via `@EntityGraph`, avoiding Hibernate in-memory collection pagination.
- **RFC 7807 Error Responses:** Centralized `@RestControllerAdvice` and Spring Security handlers return structured `ProblemDetail` payloads (`400`, `401`, `403`, `404`, `405`, `409`, `500`).

## Architecture & Database Schema

```text
src/main/java/com/ecommerce
├── config        # OpenAPI / Swagger Bearer JWT configuration
├── controller    # Versioned REST controllers (/api/v1/auth, /api/v1/products, /api/v1/orders)
├── dto           # Java record request/response DTOs with Bean Validation
├── entity        # JPA entities (User, Role, Product, Inventory, Order, OrderItem, IdempotencyRecord)
├── exception     # Domain exceptions & RFC 7807 GlobalExceptionHandler
├── mapper        # MapStruct DTO <-> Entity mappers
├── repository    # Spring Data JPA repositories & custom JPQL search/pagination queries
├── security      # JwtService, JwtAuthenticationFilter, SecurityConfig & AuthenticatedUser
└── service       # Transactional business logic, auth, idempotency & retry boundaries
```

### Flyway Migrations (`src/main/resources/db/migration`)

1. **`V1__init.sql`:** Core tables (`product`, `inventory`, `orders`, `order_items`), foreign keys, and inventory `@Version`.
2. **`V2__snapshot_order_product_name_and_timezone.sql`:** Snapshots `product_name` at purchase time and migrates order timestamps to `TIMESTAMP WITH TIME ZONE`.
3. **`V3__hardening_constraints_and_timestamps.sql`:** Adds `@Version` to `orders`, enforces `CHECK (stock >= 0)` and `CHECK (quantity > 0)`, and standardizes product timestamps to UTC `TIMESTAMP WITH TIME ZONE`.
4. **`V4__create_idempotency_keys.sql`:** Creates the `idempotency_keys` table with unique key constraints and SHA-256 request hashes to guarantee at-most-once order execution.
5. **`V5__create_users_and_order_ownership.sql`:** Creates the `users` table (`CUSTOMER`, `ADMIN` role constraint) and adds `orders.user_id` foreign key and index for order ownership.

## Getting Started

### Prerequisites

- Java 17+
- Docker Desktop (for Docker Compose and Testcontainers)

### 1. Clone the Repository

```bash
git clone [https://github.com/Lohitakshya-Sharma/-Ecom-backend.git](https://github.com/Lohitakshya-Sharma/-Ecom-backend.git)
cd ecommerce
```

### 2. Configure Environment Variables

Copy `.env.example` to `.env` and set your PostgreSQL password:

```bash
cp .env.example .env
```

```env
DB_USERNAME=postgres
DB_PASSWORD=postgres
```

### 3. Run with Docker Compose (Recommended)

Starts PostgreSQL 17 and the Spring Boot application with container healthchecks:

```bash
docker compose up --build
```

- **API Base URL:** `http://localhost:8080/api/v1`
- **Swagger UI:** `http://localhost:8080/swagger-ui.html`
- **Health Check:** `http://localhost:8080/actuator/health`

### 4. Run Locally with Maven

Start only the PostgreSQL container (`localhost:5433`) and run Spring Boot locally:

```bash
docker compose up -d db
DB_PASSWORD=postgres ./mvnw spring-boot:run
```

## API Endpoints

### Authentication (`/api/v1/auth`)

| Method | Endpoint | Access | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/auth/register` | Public | Register a new `CUSTOMER` account and receive a JWT (`201 Created`) |
| `POST` | `/api/v1/auth/login` | Public | Authenticate credentials and receive a Bearer JWT (`200 OK`) |

### Products (`/api/v1/products`)

| Method | Endpoint | Access | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/products` | `ADMIN` | Create a new product with initial inventory stock (`201 Created`) |
| `GET` | `/api/v1/products` | Public | List products with pagination (`page`, `size`) |
| `GET` | `/api/v1/products/{id}` | Public | Retrieve a product by ID |
| `PUT` | `/api/v1/products/{id}` | `ADMIN` | Update product metadata (`name`, `description`, `price`, `active`) |
| `PATCH` | `/api/v1/products/{id}/stock` | `ADMIN` | Adjust inventory stock by a positive or negative `delta` |
| `DELETE` | `/api/v1/products/{id}` | `ADMIN` | Delete a product (`204 No Content`) |
| `POST` | `/api/v1/products/{id}/purchase` | Authenticated | Purchase a specific quantity directly |
| `GET` | `/api/v1/products/search` | Public | Search by keyword, filter by `active`, sort (`id`, `name`, `price`), and paginate |

### Orders (`/api/v1/orders`)

| Method | Endpoint | Access | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/orders` | Authenticated | Create a multi-item order (`PENDING`) and deduct stock atomically (`201 Created`, supports `Idempotency-Key`) |
| `GET` | `/api/v1/orders/my` | Authenticated | List the authenticated customer's own orders with pagination |
| `GET` | `/api/v1/orders` | `ADMIN` | List all orders across all users with pagination |
| `GET` | `/api/v1/orders/{orderId}` | Owner or `ADMIN` | Retrieve order details and line-item snapshots by ID |
| `PATCH` | `/api/v1/orders/{orderId}/confirm` | `ADMIN` | Confirm a `PENDING` order (`PENDING → CONFIRMED`) |
| `PATCH` | `/api/v1/orders/{orderId}/cancel` | Owner or `ADMIN` | Cancel a `PENDING` order (`PENDING → CANCELLED`) and restore stock |

## Testing

Ensure Docker Desktop is running, then execute the full test suite:

```bash
./mvnw test
```

- **47 Automated Tests:** Covers service unit tests, MockMvc validation, JWT authentication & RBAC integration tests, per-user order ownership, Flyway `V1`–`V5` schema validation against Testcontainers PostgreSQL 17, idempotency replay/conflict tests, and multi-threaded `ExecutorService` concurrency tests proving zero overselling.
- **Continuous Integration:** Every push and pull request to `main` automatically runs `./mvnw clean verify` and verifies `docker build` via `.github/workflows/ci.yml`.