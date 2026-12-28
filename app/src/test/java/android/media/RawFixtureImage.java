package android.media;

/** The SDK Image constructor is package-private. Only the lease lifetime is tested here. */
public final class RawFixtureImage extends Image {
    public long timestamp;
    public boolean closed;
    public void close() { closed = true; }
    public long getTimestamp() { if (closed) throw new IllegalStateException(); return timestamp; }
    public int getFormat() { return 32; }
    public int getWidth() { return 4096; }
    public int getHeight() { return 3072; }
    public Plane[] getPlanes() { throw new UnsupportedOperationException(); }
}
