#!/usr/bin/env bash
#
# Запуск сервиса одной командой:
#   ./run.sh
#   ./run.sh ollama
#   OPENAI_API_KEY=... ./run.sh openai
#   PORT=8090 ./run.sh
#   PROFILE=demo PORT=8090 ./run.sh
#
# ollama — локальный Ollama вместо mock. Модель задаётся OLLAMA_MODEL
# (по умолчанию qwen2.5:14b), адрес — OLLAMA_BASE_URL, таймаут проверки
# демо-мероприятий — OLLAMA_SEED_TIMEOUT (по умолчанию 300s), таймаут одной
# проверки — OLLAMA_CHECKING_TIMEOUT (по умолчанию 180s: на CPU 14b отвечает
# 40–140 секунд, дефолтные 60 секунд из SPEC на этой модели не успевают).
#
# openai — OpenAI-совместимый API. Ключ читается только из переменной
# окружения OPENAI_API_KEY. Адрес и модель задаются OPENAI_BASE_URL
# (по умолчанию https://api.openai.com/v1) и OPENAI_MODEL
# (по умолчанию gpt-4.1-mini).
#
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROFILE="${PROFILE:-demo}"
START_PORT="${PORT:-8080}"
PORT_WAS_SET="${PORT:-}"
MODE="${1:-}"
OPENAI_BASE_URL="${OPENAI_BASE_URL:-https://api.openai.com/v1}"
OPENAI_MODEL="${OPENAI_MODEL:-gpt-4.1-mini}"
OLLAMA_BASE_URL="${OLLAMA_BASE_URL:-http://localhost:11434}"
OLLAMA_MODEL="${OLLAMA_MODEL:-qwen2.5:14b}"
OLLAMA_SEED_TIMEOUT="${OLLAMA_SEED_TIMEOUT:-300s}"
OLLAMA_CHECKING_TIMEOUT="${OLLAMA_CHECKING_TIMEOUT:-180s}"

if [ "$#" -gt 1 ]; then
    echo "Ожидается не больше одного аргумента: ollama или openai." >&2
    echo "Использование: ./run.sh [ollama|openai]" >&2
    exit 1
fi

AGENT_ARGS=""
case "$MODE" in
    ollama)
        OLLAMA_BASE_URL="${OLLAMA_BASE_URL%/}"
        OLLAMA_TAGS="$(curl -sf -m 3 "$OLLAMA_BASE_URL/api/tags" || true)"
        if [ -z "$OLLAMA_TAGS" ]; then
            echo "Ollama недоступен по адресу $OLLAMA_BASE_URL." >&2
            echo "Запустите Ollama и повторите: ollama serve" >&2
            exit 1
        fi
        OLLAMA_MODEL_RESOLVED="$OLLAMA_MODEL"
        case "${OLLAMA_MODEL##*/}" in
            *:*) ;;
            *) OLLAMA_MODEL_RESOLVED="$OLLAMA_MODEL:latest" ;;
        esac
        if ! printf '%s' "$OLLAMA_TAGS" | tr -d ' ' | grep -Fq "\"name\":\"$OLLAMA_MODEL_RESOLVED\""; then
            echo "Модель $OLLAMA_MODEL не найдена в Ollama." >&2
            echo "Установите её: ollama pull $OLLAMA_MODEL" >&2
            exit 1
        fi

        AGENT_ARGS=" --moderation.agent.provider=ollama"
        AGENT_ARGS+=" --moderation.agent.ollama.base-url=$OLLAMA_BASE_URL"
        AGENT_ARGS+=" --moderation.agent.ollama.model=$OLLAMA_MODEL_RESOLVED"
        # Реальная модель проверяет демо-мероприятия дольше mock.
        AGENT_ARGS+=" --moderation.demo.seed-timeout=$OLLAMA_SEED_TIMEOUT"
        # На CPU 14b отвечает 40–140 секунд, дефолтных 60 секунд не хватает.
        AGENT_ARGS+=" --moderation.checking-timeout=$OLLAMA_CHECKING_TIMEOUT"
        echo "LLM: Ollama ($OLLAMA_MODEL_RESOLVED, $OLLAMA_BASE_URL)"
        ;;
    openai)
        if [ -z "${OPENAI_API_KEY:-}" ]; then
            echo "Не задан OPENAI_API_KEY." >&2
            echo "Запуск: OPENAI_API_KEY=... ./run.sh openai" >&2
            exit 1
        fi

        AGENT_ARGS=" --moderation.agent.provider=openai"
        echo "LLM: OpenAI-совместимый API ($OPENAI_MODEL, $OPENAI_BASE_URL)"
        ;;
    "")
        echo "LLM: mock (реальный LLM не выбран)"
        ;;
    *)
        echo "Неизвестный режим: $MODE." >&2
        echo "Использование: ./run.sh [ollama|openai]" >&2
        exit 1
        ;;
esac

port_is_free() {
    ! lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1
}

PORT="$START_PORT"
if ! port_is_free "$PORT"; then
    if [ -n "$PORT_WAS_SET" ]; then
        echo "Порт $PORT занят. Освободите его или укажите другой: PORT=<порт> ./run.sh" >&2
        exit 1
    fi
    FOUND=""
    for candidate in $(seq "$START_PORT" $((START_PORT + 9))); do
        if port_is_free "$candidate"; then
            FOUND="$candidate"
            break
        fi
    done
    if [ -z "$FOUND" ]; then
        echo "Не нашёл свободный порт в диапазоне $START_PORT-$((START_PORT + 9)). Укажите его вручную: PORT=<порт> ./run.sh" >&2
        exit 1
    fi
    echo "Порт $START_PORT занят, использую $FOUND." >&2
    PORT="$FOUND"
fi

echo "Портал:   http://localhost:$PORT/"
echo "Сервис:   http://localhost:$PORT/thanks.html"
echo "Swagger:  http://localhost:$PORT/swagger-ui.html"
echo

cd "$ROOT_DIR/backend"
exec ./gradlew bootRun --args="--spring.profiles.active=$PROFILE --server.port=$PORT$AGENT_ARGS"
