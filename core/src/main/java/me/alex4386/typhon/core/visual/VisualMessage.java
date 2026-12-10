package me.alex4386.typhon.core.visual;

/** Anything sent over {@link VisualProtocol#CHANNEL}. */
public sealed interface VisualMessage permits Hello, VolcanoVisual {}
