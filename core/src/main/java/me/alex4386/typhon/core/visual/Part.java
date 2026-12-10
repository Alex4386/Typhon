package me.alex4386.typhon.core.visual;

/**
 * One piece of a message too long to send whole ({@link Chunker}). A receiver puts the pieces of a
 * stream together with a {@link Reassembler}; the pieces of one stream may arrive in any order.
 *
 * @param stream sender's id of the message, unique among the streams it has open with this peer
 * @param index 0 to {@code count − 1}
 * @param count pieces of the message, at least 1
 * @param bytes this piece of the encoded message
 */
public record Part(int stream, int index, int count, byte[] bytes) implements VisualMessage {}
