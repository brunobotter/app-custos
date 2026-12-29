FROM golang:1.24-bookworm AS build
RUN apt-get update && apt-get install -y --no-install-recommends libsqlite3-dev && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY go.mod *.go dashboard.html ./
RUN CGO_ENABLED=1 go test ./... && CGO_ENABLED=1 go build -trimpath -o /custos .

FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends libsqlite3-0 && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /custos /usr/local/bin/custos
ENTRYPOINT ["custos"]
CMD ["-container", "-listen", "0.0.0.0:8085"]
