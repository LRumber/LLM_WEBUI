package com.lmplatform.workshop;

import java.io.IOException;
import java.net.http.HttpResponse;

final class BoundedReportBody implements HttpResponse.BodySubscriber<byte[]> {
    private final java.util.concurrent.CompletableFuture<byte[]> body = new java.util.concurrent.CompletableFuture<>();
    private final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
    private final int limit;
    private java.util.concurrent.Flow.Subscription subscription;
    BoundedReportBody(int limit) { this.limit = limit; }
    public java.util.concurrent.CompletionStage<byte[]> getBody() { return body; }
    public void onSubscribe(java.util.concurrent.Flow.Subscription value) { subscription = value; value.request(1); }
    public void onNext(java.util.List<java.nio.ByteBuffer> buffers) {
        for (var buffer : buffers) {
            if (buffer.remaining() > limit - bytes.size()) {
                subscription.cancel();
                body.completeExceptionally(new IOException("Report response too large"));
                return;
            }
            byte[] chunk = new byte[buffer.remaining()];
            buffer.get(chunk);
            bytes.writeBytes(chunk);
        }
        subscription.request(1);
    }
    public void onError(Throwable error) { body.completeExceptionally(error); }
    public void onComplete() { body.complete(bytes.toByteArray()); }
}
