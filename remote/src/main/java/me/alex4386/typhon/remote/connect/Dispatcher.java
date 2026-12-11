package me.alex4386.typhon.remote.connect;

import com.google.protobuf.Descriptors.MethodDescriptor;
import com.google.protobuf.Descriptors.ServiceDescriptor;
import com.google.protobuf.Message;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * The methods of the services, by path ({@code /typhon.remote.v1.VolcanoService/List}), for
 * {@link Call}. Built from the generated service descriptors: every method of a service must have a
 * handler, or {@link Builder#build} fails.
 */
public final class Dispatcher {
    /** The only codec served: binary protobuf. */
    public static final String PROTOCOL = "connectrpc.1+proto";

    /** A unary method. */
    public interface Unary<I extends Message, O extends Message> {
        CompletionStage<O> call(I request, Metadata metadata);
    }

    /** A server-streaming method: {@code out} sends each message; the stage completes at the end. */
    public interface ServerStream<I extends Message, O extends Message> {
        CompletionStage<Void> call(I request, Metadata metadata, Consumer<O> out);
    }

    /** Runs before every call; throws to refuse it (the session key). */
    public interface Guard {
        void check(Metadata metadata);
    }

    /** One method. */
    record Route(MethodDescriptor method, Message prototype, ServerStream<Message, Message> handler) {}

    private final Map<String, Route> routes;
    final Guard guard;

    private Dispatcher(Map<String, Route> routes, Guard guard) {
        this.routes = Map.copyOf(routes);
        this.guard = guard;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** {@code /<service full name>/<method name>}. */
    public static String path(MethodDescriptor m) {
        return "/" + m.getService().getFullName() + "/" + m.getName();
    }

    Route route(String path) {
        return routes.get(path);
    }

    public static final class Builder {
        private final Map<String, Route> routes = new HashMap<>();
        private Guard guard = m -> {};

        public Builder guard(Guard guard) {
            this.guard = guard;
            return this;
        }

        @SuppressWarnings("unchecked")
        public <I extends Message, O extends Message> Builder unary(MethodDescriptor method, I prototype, Unary<I, O> handler) {
            return add(method, prototype, false, (req, md, out) -> handler.call((I) req, md).thenAccept(o -> out.accept(o)));
        }

        @SuppressWarnings("unchecked")
        public <I extends Message, O extends Message> Builder serverStream(MethodDescriptor method, I prototype, ServerStream<I, O> handler) {
            return add(method, prototype, true, (req, md, out) -> handler.call((I) req, md, o -> out.accept(o)));
        }

        private Builder add(MethodDescriptor method, Message prototype, boolean stream, ServerStream<Message, Message> handler) {
            if (method.isClientStreaming()) throw new IllegalArgumentException(path(method) + ": client streaming is not served");
            if (method.isServerStreaming() != stream)
                throw new IllegalArgumentException(path(method) + " is " + (stream ? "not " : "") + "server streaming");
            if (!prototype.getDescriptorForType().getFullName().equals(method.getInputType().getFullName()))
                throw new IllegalArgumentException(path(method) + " takes " + method.getInputType().getFullName());
            if (routes.putIfAbsent(path(method), new Route(method, prototype, handler)) != null)
                throw new IllegalArgumentException(path(method) + " twice");
            return this;
        }

        /** Checks that the handlers are exactly the methods of {@code services}. */
        public Dispatcher build(ServiceDescriptor... services) {
            List<String> missing = new ArrayList<>();
            int expected = 0;
            for (ServiceDescriptor s : services) {
                for (MethodDescriptor m : s.getMethods()) {
                    expected++;
                    if (!routes.containsKey(path(m))) missing.add(path(m));
                }
            }
            if (!missing.isEmpty()) throw new IllegalStateException("no handler for " + missing);
            if (expected != routes.size()) throw new IllegalStateException("a handler for a method of no service given");
            return new Dispatcher(routes, guard);
        }
    }
}
