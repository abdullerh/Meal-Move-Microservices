# 🍔 MealMove

**Campus food delivery platform built on a Spring Boot microservices backend.**

MealMove connects students at Ahmadu Bello University, Zaria with campus food vendors and delivery riders. The backend is split into independent services that communicate through Apache Kafka.

![Java](https://img.shields.io/badge/Java-ED8B00?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-4169E1?style=flat-square&logo=postgresql&logoColor=white)
![Kafka](https://img.shields.io/badge/Apache_Kafka-231F20?style=flat-square&logo=apachekafka&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-2496ED?style=flat-square&logo=docker&logoColor=white)

---

## 🏗️ Architecture

```
                ┌──────────────┐
  Client ──────▶│  API Gateway │
                └──────┬───────┘
          ┌────────────┼─────────────┐
          ▼            ▼             ▼
   ┌────────────┐ ┌──────────┐ ┌────────────┐
   │ Auth       │ │ Order    │ │ Vendor     │   ... (edit to match your services)
   │ Service    │ │ Service  │ │ Service    │
   └─────┬──────┘ └────┬─────┘ └─────┬──────┘
         │             │             │
         ▼             ▼             ▼
     PostgreSQL ◀── Apache Kafka (events) ──▶ PostgreSQL
```

## ✨ Features

### Auth service
- JWT access tokens (and refresh tokens, if implemented)
- Spring Security filter chain with stateless sessions
- Role-based access control: `CUSTOMER`, `VENDOR`, `RIDER`, `ADMIN`
- Flyway-managed schema migrations

### Messaging
- Kafka topics for domain events (e.g. `user.registered`, `order.placed`)
- Services stay loosely coupled and react to events asynchronously

## 🛠️ Tech stack

| Layer | Technology |
|---|---|
| Language | Java 21 *(edit to your version)* |
| Framework | Spring Boot, Spring Security, Spring Data JPA |
| Database | PostgreSQL 18 |
| Migrations | Flyway |
| Messaging | Apache Kafka |
| Auth | JWT |
| Containers | Docker, Docker Compose |

## 🚀 Getting started

### Prerequisites
- Java 21+
- Docker & Docker Compose
- Maven

### Run locally
```bash
git clone https://github.com/YOUR-USERNAME/mealmove.git
cd mealmove

# start Postgres + Kafka
docker compose up -d

# run the auth service
cd auth-service
./mvnw spring-boot:run
```

### Environment variables
Create a `.env` file (never commit it):
```env
DB_URL=jdbc:postgresql://localhost:5432/mealmove_auth
DB_USERNAME=postgres
DB_PASSWORD=your_password
JWT_SECRET=your_long_random_secret
KAFKA_BOOTSTRAP_SERVERS=localhost:9092
```

## 📡 API (auth service)

| Method | Endpoint | Description | Auth |
|---|---|---|---|
| POST | `/api/v1/auth/register` | Register a new user | Public |
| POST | `/api/v1/auth/login` | Log in, returns JWT | Public |
| POST | `/api/v1/auth/refresh` | Refresh access token | Refresh token |
| GET | `/api/v1/users/me` | Current user profile | Bearer JWT |

*(Edit to match your real endpoints.)*

## 🗺️ Roadmap

- [x] Auth service with JWT + RBAC
- [x] Kafka integration
- [ ] Order service
- [ ] Vendor & menu service
- [ ] Rider assignment & live tracking
- [ ] React Native mobile app

## 👤 Author

**Abdullahi Shuaibu**, Founder & Lead Developer
[LinkedIn](https://www.linkedin.com/in/abdullahi-shuaibu-145b25343/) · [Email](mailto:abdullahimoha750@gmail.com)
