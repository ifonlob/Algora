package es.retolab;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

final class Http {
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build();

    private Http() {}

    static HttpResponse<byte[]> send(HttpRequest request, int limit, int seconds) throws IOException, InterruptedException {
        return send(request, limit, seconds, () -> false);
    }

    static HttpResponse<byte[]> send(HttpRequest request, int limit, int seconds, BooleanSupplier canceled)
            throws IOException, InterruptedException {
        if (canceled.getAsBoolean()) throw new CancellationException();
        var future = CLIENT.sendAsync(request, ignored -> HttpResponse.BodySubscribers.fromSubscriber(new Bounded(limit),
                subscriber -> subscriber.buffer.toByteArray()));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        try {
            while (System.nanoTime() < deadline) {
                if (canceled.getAsBoolean()) throw new CancellationException();
                try {
                    return future.get(250, TimeUnit.MILLISECONDS);
                } catch (TimeoutException ignored) {
                    // La consulta de cancelación también cubre una respuesta remota que no llega.
                }
            }
            throw new IOException("La respuesta superó el tiempo disponible");
        } catch (ExecutionException e) {
            throw new IOException("Respuesta no disponible o incompleta", e);
        } finally {
            if (!future.isDone()) future.cancel(true);
        }
    }

    private static final class Bounded implements Flow.Subscriber<List<ByteBuffer>> {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final int limit;
        private Flow.Subscription subscription;

        Bounded(int limit) { this.limit = limit; }

        @Override public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            value.request(1);
        }

        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer data : buffers) {
                if (data.remaining() > limit - buffer.size()) {
                    subscription.cancel();
                    throw new IllegalStateException("Respuesta demasiado grande");
                }
                byte[] chunk = new byte[data.remaining()];
                data.get(chunk);
                buffer.writeBytes(chunk);
            }
            subscription.request(1);
        }

        @Override public void onError(Throwable ignored) {}
        @Override public void onComplete() {}
    }
}
