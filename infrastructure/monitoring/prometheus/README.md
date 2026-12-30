# Prometheus local

Start this compose file together with the main local stack so Prometheus can join
the shared `services-network`:

```text
PROMETHEUS_METRICS_TOKEN_FILE=.../metrics-token
```

The token file is intentionally not versioned. Its token must be authorized for
the `metrics` scope required by every scraped service. Prometheus is bound to
loopback only; `/actuator/prometheus` remains protected by each service and is
not routed through the public API Gateway.
