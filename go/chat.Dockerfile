# voters-chat, the chat service, go/cmd/voters-chat, with Claude Code, which it runs headless for each question, see
# go/internal/chat. Built from the go folder by bin/build-images.sh:
#   docker build -f go/chat.Dockerfile --build-arg CMD=voters-chat -t voters-chat go
# Claude Code is its native binary, from the npm package for the image's platform, so the image needs no Node. Its
# version is pinned, CLAUDE_CODE_VERSION: raise it, and the image's version, to update it, and run the chat's Claude
# Code tests, go test -tags claudecode ./internal/chat/, with it, as CI does.
FROM golang:1.25 AS build
ARG CMD=voters-chat
ARG VERSION=dev
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY cmd ./cmd
COPY internal ./internal
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w -X main.version=${VERSION}" -o /out/app ./cmd/${CMD}

FROM docker.io/library/node:22-bookworm-slim AS claude
ARG CLAUDE_CODE_VERSION=2.1.352
RUN npm install -g --no-fund --no-audit "@anthropic-ai/claude-code@${CLAUDE_CODE_VERSION}" \
    && cp "$(readlink -f "$(npm root -g)/@anthropic-ai/claude-code/bin/claude.exe")" /claude \
    && HOME=/tmp /claude --version

FROM docker.io/library/debian:bookworm-slim
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates \
    && rm -rf /var/lib/apt/lists/*
COPY --from=claude /claude /usr/local/bin/claude
COPY --from=build /out/app /app
USER 10001:10001
ENV CLAUDE_BIN=/usr/local/bin/claude
ENTRYPOINT ["/app"]
