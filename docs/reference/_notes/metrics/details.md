## Histograms

`rpgapi_request_duration_seconds` and `rpgapi_backend_call_duration_seconds` have the same buckets, in seconds: 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30 and 60, then `+Inf`. They go from what a mock answers within to twice the default call timeout of 30 seconds. They are fixed, so that two gateways can be compared.

## Outcomes of a call

`outcome` of `rpgapi_backend_calls_total` is one of:

- `ok`: the program answered;
- `program_error`: the program answered with its own error, through its error convention;
- `timeout`: the call did not answer within `callTimeoutSeconds`;
- `connection`: no connection, because the system was not reachable, every connection of the pool was in use, or the sign-on was refused;
- `other`: any other failure, such as a missing program or an escape message.

## See them in a dashboard

[Dashboards for the metrics](/docs/guides/dashboards-for-the-metrics/) starts Prometheus and Grafana beside the gateway, with one dashboard built only on the metrics of this page.

## After a reload

When a reload switches to a new set of bundles, the series of operations that are no longer served are no longer written; the counters of those still served keep their values. `rpgapi_bundle_info` always lists the bundles served now.
