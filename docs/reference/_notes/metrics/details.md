## Histograms

`rpgapi_request_duration_seconds` and `rpgapi_backend_call_duration_seconds` have the same buckets, in seconds: 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30 and 60, then `+Inf`. They go from what a mock answers within to twice the default call timeout of 30 seconds. They are fixed, so that two gateways can be compared.

## Sizes of requests and answers

`rpgapi_request_size_bytes` and `rpgapi_response_size_bytes` count the same requests as `rpgapi_request_duration_seconds`, with the same labels and the same rule for empty labels. Their buckets are the same for both, in bytes, in steps of four: 128, 512, 2048, 8192, 32768, 131072, 524288, 2097152 and 8388608, then `+Inf`. 2097152 (2 MiB) is the largest body the listener accepts by default; 8388608 is one step beyond it. The size is a number that is observed, never a label.

The size of a request is the number of bytes of its body that the gateway read. A request whose body the gateway did not read, because it matched no operation or was refused first, is observed as 0. A body over the limit of the gateway is read up to one byte beyond it. The size of an answer is the number of bytes of its body; an answer without a body, such as a 304, is 0.

Each histogram adds, for each operation of each environment, 9 buckets and `+Inf`, a sum and a count: 12 series. The two together add 24 series for each operation of each environment, so 1,200 series for a gateway with fifty operations in one environment, and 3,600 with three.

## The last reload

`rpgapi_last_reload_timestamp_seconds` and `rpgapi_last_reload_duration_seconds` are written for an outcome (`switched`, `refused`, `failed`) only after a reload with that outcome has happened since the gateway started. The duration is measured from the moment the changed bundle files were seen at rest (unchanged for two polls) to the switch or the refusal, as the `durationMs` of the `reloaded` line of the log is; for `failed` it is the time until the failure. Each reload with an outcome replaces the previous values of that outcome. The counter `rpgapi_reloads_total` still counts them all.

## The process and the JVM

These names and types are those of the Prometheus client for Java (`prometheus/client_java`, version 1.10.0, 2026-10-16), read from the JVM's own management interfaces; the gateway has no library for them. They differ from that client in one way: where the JVM gives no limit of a memory area, the client writes -1 and the gateway writes nothing. File descriptors exist on Linux and macOS and are not written on Windows. `gc` is the name of a collector as the JVM gives it, such as `G1 Young Generation`; `jvm_gc_collection_seconds` is a summary with a count and a sum and no quantiles.

`rpgapi_start_time_seconds` and `process_start_time_seconds` are the same instant, the start of the process, under the name of the gateway and under the standard name.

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
