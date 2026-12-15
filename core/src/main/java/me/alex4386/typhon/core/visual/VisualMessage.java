package me.alex4386.typhon.core.visual;

/** Anything sent over {@link VisualProtocol#CHANNEL}. */
public sealed interface VisualMessage permits Hello, VolcanoVisual, Part, InspectState, InspectControl, PlumbingState,
        MagmaCellsState, HeatSlice, GasState, FeaturesState, EffectsState, InspectCells, PaletteSection, BombsState, PdcState {}
