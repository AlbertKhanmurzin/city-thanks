<div align="center">
  <img src="docs/images/banner.svg" alt="Город говорит спасибо — мероприятия, баллы и награды с ИИ-модерацией" width="100%">

  <p>
    <strong>Full-stack MVP городского сервиса: от участия в мероприятии до награды.</strong><br>
    Java 21 · Spring Boot 3 · LLM-агент · человек принимает финальное решение
  </p>

  <p>
    <img src="https://img.shields.io/badge/Java-21-ED8B00?style=flat-square&logo=openjdk&logoColor=white" alt="Java 21">
    <img src="https://img.shields.io/badge/Spring_Boot-3-6DB33F?style=flat-square&logo=springboot&logoColor=white" alt="Spring Boot 3">
    <img src="https://img.shields.io/badge/Gradle-02303A?style=flat-square&logo=gradle&logoColor=white" alt="Gradle">
    <img src="https://img.shields.io/badge/Vanilla_JS-F7DF1E?style=flat-square&logo=javascript&logoColor=black" alt="Vanilla JS">
    <img src="https://img.shields.io/badge/JUnit_5_+_ArchUnit-25A162?style=flat-square&logo=junit5&logoColor=white" alt="JUnit 5 and ArchUnit">
  </p>

  <p>
    <a href="#возможности">Возможности</a> ·
    <a href="#как-работает-модерация">Как работает модерация</a> ·
    <a href="#быстрый-старт">Быстрый старт</a> ·
    <a href="#архитектура">Архитектура</a> ·
    <a href="docs/API.md">API</a>
  </p>
</div>

Проект команды **JSON** для кейса №2 хакатона «Моя Казань». Жители участвуют в городских мероприятиях, получают баллы и обменивают их на награды. Главная особенность — **автоматическая проверка заявок с human-in-the-loop**: скрипты и LLM снимают рутину с модератора, но не публикуют мероприятие самостоятельно.

## Интерфейс

| Каталог и баланс жителя | Очередь модератора |
|:---:|:---:|
| ![Каталог мероприятий и баланс жителя](docs/images/catalog.jpg) | ![Заявки с рекомендациями ИИ в кабинете модератора](docs/images/moderation.jpg) |

Демо-профиль сразу наполнен мероприятиями, заявками с разными вердиктами, наградами и историей участия — сценарий можно показать без ручной подготовки.

## Возможности

- **Автомодерация.** Пять детерминированных проверок отсекают формальные нарушения; LLM-агент оценивает смысл заявки и возвращает `ALLOW`, `REVIEW` или `DENY`.
- **Три роли.** Житель участвует и копит баллы, организатор управляет мероприятиями и QR, модератор видит рекомендации ИИ, diff версий и аудит.
- **Три механики участия.** Закрытый опрос, QR с предрегистрацией или walk-in, секретное слово. Повторное участие отклоняется.
- **Баллы и награды.** Идемпотентный журнал начислений и списаний, проверка баланса и остатка, обмен баллов на промокоды и сертификаты.
- **Безопасный контур.** Таймаут или некорректный ответ LLM переводит заявку в `REVIEW`; внутренние `summary`, `reasoning`, `riskFlags` доступны только модератору.

## Как работает модерация

```mermaid
flowchart LR
    A["Организатор<br/>создаёт заявку"] --> B{"5 скрипт-проверок"}
    B -- "нарушение" --> D["DENY<br/>без публикации"]
    B -- "успешно" --> C{"LLM-агент"}
    C -- "ALLOW" --> E["Допущен ИИ<br/>ждёт модератора"]
    C -- "REVIEW / сбой" --> F["Очередь REVIEW"]
    C -- "DENY" --> D
    E --> G{"Модератор"}
    F --> G
    G -- "ALLOW" --> H["Публикация"]
    G -- "DENY / REVIEW" --> D
    H --> I["Участие → баллы → награда"]
```

> **Главный инвариант:** `ALLOW` агента — только рекомендация и флаг «допущен ИИ». Публикация возможна исключительно после `ALLOW` модератора.

Эффекты вердиктов вынесены в отдельный реестр, поэтому конвейер не зависит от разбросанных условий по кодам. Редактирование создаёт новую неизменяемую версию мероприятия и запускает проверку заново; решения модератора защищены проверкой `expectedVersion`.

## Быстрый старт

Нужна только **Java 21** — Gradle Wrapper, frontend и демо-данные уже в репозитории. API-ключ для запуска не требуется.

```bash
git clone https://github.com/AlbertKhanmurzin/JSON-The-city-says-thank-you.git
cd JSON-The-city-says-thank-you
./run.sh
```

По умолчанию доступны:

- Сервис: <http://localhost:8080/thanks.html>
- Портал «Моя Казань»: <http://localhost:8080/>
- Swagger UI: <http://localhost:8080/swagger-ui.html>

Если порт занят, скрипт выберет свободный и напечатает актуальные адреса. Запуск использует детерминированный mock-агент, поэтому демо воспроизводимо и работает офлайн после загрузки зависимостей.

### Демо-пользователи

Пользователь переключается в шапке сервиса; в API роль передаётся заголовком `X-Demo-User`.

| Пользователь | Логин | Что посмотреть |
|---|---|---|
| Айгуль | `resident` | Каталог, три способа участия, баланс и награды |
| Ренат | `organizer` | Создание и редактирование мероприятия, QR, участники |
| Эльвира | `moderator` | Очередь заявок, рекомендации ИИ, diff, аудит и публикация |

Для дополнительных сценариев также доступны `resident2` и `resident3`.

<details>
<summary><strong>Подключить реальную LLM вместо mock</strong></summary>

### OpenAI-совместимый API

```bash
export OPENAI_API_KEY="sk-..."
./run.sh openai
```

По умолчанию: `https://api.openai.com/v1`, модель `gpt-4.1-mini`. Переопределяются через `OPENAI_BASE_URL` и `OPENAI_MODEL`.

### Локальная Ollama

```bash
ollama pull qwen2.5:7b
./run.sh ollama
```

Адрес и модель переопределяются через `OLLAMA_BASE_URL` и `OLLAMA_MODEL`. Скрипт проверит доступность Ollama и наличие модели до запуска.

В mock-режиме вердикт можно задать маркером в описании мероприятия: `[MOCK:ALLOW]`, `[MOCK:REVIEW]`, `[MOCK:DENY]`, `[MOCK:ERROR]`, `[MOCK:TIMEOUT]`, `[MOCK:INVALID]`.

</details>

### Тесты

```bash
cd backend
./gradlew test
```

Набор включает unit-тесты, MockMvc, ArchUnit-проверку архитектурных границ и сквозной `DemoScenarioE2ETest`. Внешняя LLM и API-ключи для тестов не нужны.

## Архитектура

Модульный монолит: **Spring Boot отдаёт REST API и статический SPA**, все данные хранятся в памяти.

| Модуль | Ответственность |
|---|---|
| `shared` | Ошибки, UTC clock, пагинация, аудит |
| `identity` | Пользователи, роли, разрешения, `X-Demo-User` |
| `event` | Мероприятия, неизменяемые версии, каталог |
| `moderation` | Проверки, реестр вердиктов, LLM-адаптеры, очередь и решения |
| `participation` | Стратегии опроса, QR и секретного слова |
| `reward` | Журнал баллов, награды и промокоды |

Внутри каждого модуля: `api` — контракты для соседей, `domain` — правила без Spring, `infra` — репозитории и адаптеры, `web` — REST-контроллеры. Межмодульные вызовы идут только через `.api`; эти границы автоматически проверяет ArchUnit.

**Документация:** [REST API](docs/API.md) · [Спецификация](docs/SPEC.md)

## Ограничения MVP

- In-memory хранилище: после перезапуска демо-данные создаются заново, базы данных нет.
- Демонстрационная идентификация через `X-Demo-User`, без регистрации, JWT и Spring Security.
- Без загрузки файлов, внешних уведомлений и интеграций с государственными сервисами.

## Команда JSON

<div align="center">
  <a href="https://github.com/AlbertKhanmurzin">
    <img src="https://github.com/AlbertKhanmurzin.png" width="72" alt="AlbertKhanmurzin"><br>
    <sub><b>Albert Khanmurzin</b></sub>
  </a>
  &nbsp;&nbsp;&nbsp;&nbsp;
  <a href="https://github.com/lavrushka21">
    <img src="https://github.com/lavrushka21.png" width="72" alt="Alyona"><br>
    <sub><b>Alyona</b></sub>
  </a>
  &nbsp;&nbsp;&nbsp;&nbsp;
  <a href="https://github.com/semsla">
    <img src="https://github.com/semsla.png" width="72" alt="Vyacheslav Semyonov"><br>
    <sub><b>Vyacheslav Semyonov</b></sub>
  </a>
</div>

---

<div align="center">
  <sub>Хакатон «Моя Казань» · Кейс №2 · 2026</sub>
</div>
