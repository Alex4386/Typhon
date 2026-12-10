package me.alex4386.typhon.core.visual;

/**
 * The handshake. A client with the mod sends it once the connection is up, with the highest protocol
 * version it speaks; the server answers with the version it will use (the lower of the two) and only
 * then starts sending {@link VolcanoVisual}s. A server that never answers has no Typhon.
 *
 * @param version protocol version, see {@link VisualProtocol#VERSION}
 * @param software name and version of the sender, for logs only
 */
public record Hello(int version, String software) implements VisualMessage {}
