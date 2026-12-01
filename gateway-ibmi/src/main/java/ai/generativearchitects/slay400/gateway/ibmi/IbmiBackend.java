package ai.generativearchitects.slay400.gateway.ibmi;

import ai.generativearchitects.slay400.gateway.log.LogFields;
import ai.generativearchitects.slay400.gateway.log.LogRedaction;
import ai.generativearchitects.slay400.gateway.metrics.Metrics;

import ai.generativearchitects.slay400.gateway.call.BackendProvider;
import ai.generativearchitects.slay400.gateway.call.BackendStart;
import ai.generativearchitects.slay400.gateway.call.OpenBackend;
import ai.generativearchitects.slay400.gateway.call.ProgramCaller;
import ai.generativearchitects.slay400.gateway.config.Backend;
import ai.generativearchitects.slay400.gateway.config.EnvironmentConfig;
import ai.generativearchitects.slay400.gateway.config.IbmiSettings;
import ai.generativearchitects.slay400.pcml.api.ApiOperation;
import java.time.Duration;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * The {@code ibmi} backend: program calls on IBM i through JT400, with the raw call for every operation (decision 114). It
 * opens one bounded pool of connections per tenant and environment. At start, unless the connect check is turned off, it opens
 * one connection, which resolves the host, signs on and sets the library list, without calling a program; that connection
 * serves the first call. The pool is kept across reloads of the bundles; the layouts are built again for each set.
 */
public final class IbmiBackend implements BackendProvider {

    /** How long a call waits for a connection when every connection of the pool is in use. */
    public static final Duration POOL_WAIT = Duration.ofSeconds(2);

    private final Function<IbmiSettings, IbmiConnector> connectors;
    private final Duration poolWait;
    private final Function<IbmiSettings, Duration> timeout;

    /** The backend with JT400 connections. */
    public IbmiBackend() {
        this(Jt400Connector::new, POOL_WAIT, settings -> Duration.ofSeconds(settings.callTimeoutSeconds()));
    }

    /**
     * A backend with another kind of connection, and other times, for tests.
     *
     * @param connectors the connector of an environment's settings
     * @param poolWait   how long a call waits for a connection
     * @param timeout    the call time-out of an environment's settings
     */
    IbmiBackend(Function<IbmiSettings, IbmiConnector> connectors, Duration poolWait, Function<IbmiSettings, Duration> timeout) {
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.poolWait = Objects.requireNonNull(poolWait, "poolWait");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
    }

    @Override
    public Backend backend() {
        return Backend.IBMI;
    }

    @Override
    public List<String> unsupported(ApiOperation operation) {
        return ProgramLayout.unsupported(operation);
    }

    @Override
    public BackendStart start(String tenant, EnvironmentConfig environment, List<ApiOperation> operations, boolean connectCheck) {
        IbmiSettings settings = environment.ibmi().orElseThrow(() -> new IllegalArgumentException("not an ibmi environment"));
        LogFields where = LogFields.of(tenant, environment.name());
        Redactor redactor = new Redactor(settings);
        // From now on no log record, the gateway's or Helidon's, can carry the host, user or libraries of this environment.
        LogRedaction.Registration redaction = LogRedaction.register(redactor::apply);
        ConnectionPool pool = new ConnectionPool(connectors.apply(settings), settings.maxConnections(), poolWait, where);
        if (connectCheck) {
            try {
                pool.prime();
            } catch (IbmiFailure failure) {
                pool.close();
                redaction.close();
                return BackendStart.failed(List.of(ConnectionPool.describe(failure)));
            }
        }
        return BackendStart.opened(new Environment(pool, timeout.apply(settings), redactor, where, redaction));
    }

    /**
     * The open backend of one environment: its pool, kept across reloads. Each set of bundles gets a caller with its own
     * layouts over this pool.
     */
    static final class Environment implements OpenBackend, Metrics.PoolGauge {
        private final ConnectionPool pool;
        private final Duration timeout;
        private final Redactor redactor;
        private final LogFields where;
        private final LogRedaction.Registration redaction;

        Environment(ConnectionPool pool, Duration timeout, Redactor redactor, LogFields where, LogRedaction.Registration redaction) {
            this.pool = pool;
            this.timeout = timeout;
            this.redactor = redactor;
            this.where = where;
            this.redaction = redaction;
        }

        @Override
        public String tenant() {
            return where.tenant().orElse("");
        }

        @Override
        public String environment() {
            return where.environment().orElse("");
        }

        @Override
        public int inUse() {
            return pool.inUse();
        }

        @Override
        public int idle() {
            return pool.idleCount();
        }

        @Override
        public int max() {
            return pool.maxConnections();
        }

        /** The pool of the environment, the same object for every set. */
        ConnectionPool pool() {
            return pool;
        }

        @Override
        public ProgramCaller callerFor(List<ApiOperation> operations) {
            Map<ApiOperation, ProgramLayout> layouts = new IdentityHashMap<>();
            for (ApiOperation operation : operations) {
                layouts.put(operation, ProgramLayout.of(operation));
            }
            return new IbmiCaller(layouts, pool, timeout, redactor, where);
        }

        @Override
        public void close() {
            pool.close();
            redaction.close();
        }
    }
}
