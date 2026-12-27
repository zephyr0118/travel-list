# Build with a verified upstream v2.8.1 checkout as ./upstream in a clean directory.
FROM golang@sha256:d545147393d9f53226bb60624f0f53a6173493c9d3eb456ec800e15b9152036e AS builder
WORKDIR /build
COPY upstream/go.mod upstream/go.sum ./
RUN go mod download
COPY upstream/xiaohongshu ./xiaohongshu
COPY upstream/errors ./errors
COPY upstream/humanize ./humanize
COPY *.go ./
RUN --mount=type=cache,target=/root/.cache/go-build CGO_ENABLED=0 go test -mod=readonly -trimpath . && CGO_ENABLED=0 go build -trimpath -mod=readonly -ldflags="-s -w" -o /out/reader .

FROM debian@sha256:8fc23199a66929a35c183c2592c022cd5a99f07fd512fc0e1b9cee4b7329fe2c AS runtime
RUN apt-get update && apt-get install --no-install-recommends -y chromium fonts-noto-cjk ca-certificates && rm -rf /var/lib/apt/lists/*
COPY --from=builder /out/reader /usr/local/bin/reader
ENV HOME=/tmp ALONG_BROWSER=/usr/bin/chromium ALONG_READER_HOME=/profile/along-note-profile
USER 10001:10001
ENTRYPOINT ["/usr/local/bin/reader"]
