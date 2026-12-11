package io.github.achakri.adar.contracts

/** Implemented by an immutable `@Serializable` data class holding one screen's UI state. */
public interface ADARScreenState

/** Implemented by a `@Serializable` sealed **class** listing one screen's events (ADR-0005). */
public interface ADARScreenEvent

/** A transient, non-persistent UI interaction (dialog, snackbar). Apps add their own subtypes. */
public interface ADARAppEffect

/** Cross-module plumbing that application code must not use. */
@RequiresOptIn(level = RequiresOptIn.Level.ERROR)
public annotation class InternalADARApi

/** Extension points for SDK add-ons. */
@RequiresOptIn(level = RequiresOptIn.Level.WARNING)
public annotation class ADARExtensionApi
