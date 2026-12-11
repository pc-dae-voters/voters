# The voters Go programs, one image per program, built from the go folder by bin/build-images.sh:
#   docker build --build-arg CMD=election-manager -t voters-election-manager go
FROM golang:1.25 AS build
ARG CMD
ARG VERSION=dev
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY cmd ./cmd
COPY internal ./internal
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w -X main.version=${VERSION}" -o /out/app ./cmd/${CMD}

FROM docker.io/library/busybox:stable-musl
COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=build /out/app /app
USER 10001:10001
ENTRYPOINT ["/app"]
