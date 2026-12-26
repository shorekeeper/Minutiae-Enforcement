package org.synergyst.minutiae.layout;

import org.synergyst.minutiae.lifecycle.LifecycleComponent;
import org.synergyst.minutiae.lifecycle.Reloadable;
import org.synergyst.minutiae.log.KernelLogger;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * Authoritative registry of invocable layouts.
 *
 * <p>The registry publishes what {@link LayoutCompiler} yields for the layout file and the externally supplied stamped definitions, and logs the findings of that compilation. Layout defects are non-fatal: defective layouts are omitted and the server continues, since manual sanctions remain available.
 *
 * <p>The published map is immutable and assigned wholesale through a volatile field, so the registry is safe for concurrent lookup across a reload.
 */
public final class LayoutRegistry implements LifecycleComponent, Reloadable {

    private final KernelLogger log;
    private final LayoutCompiler compiler;
    private final Supplier<List<LayoutDefinition>> stampedSupplier;

    private volatile Map<String, Layout> invocable = Collections.emptyMap();

    /**
     * Creates the registry.
     *
     * @param log             diagnostic logger
     * @param compiler        the layout compiler
     * @param stampedSupplier supplies the stamped definitions, consulted on boot and on every reload; null for none
     */
    public LayoutRegistry(final KernelLogger log,
                          final LayoutCompiler compiler,
                          final Supplier<List<LayoutDefinition>> stampedSupplier) {
        this.log = log;
        this.compiler = compiler;
        this.stampedSupplier = stampedSupplier;
    }

    @Override
    public String tag() {
        return "layouts";
    }

    @Override
    public String reloadTag() {
        return "layouts";
    }

    @Override
    public void reload() {
        // boot() compiles from the current file and stamped definitions and publishes by wholesale assignment; it is idempotent and serves directly as the reload path.
        boot();
    }

    @Override
    public void boot() {
        final List<LayoutDefinition> stamped = stampedSupplier == null ? null : stampedSupplier.get();
        final LayoutCompiler.Compiled compiled = compiler.compile(stamped == null ? List.of() : stamped);
        for (final LayoutCompiler.Note note : compiled.notes()) {
            switch (note.level()) {
                case TRACE -> log.trace("layouts", "%s", note.message());
                case WARN -> log.warn("layouts", "%s", note.message());
                case ERROR -> log.error("layouts", "%s", note.message());
            }
        }
        this.invocable = compiled.invocable();
        log.info("layouts", "registry ready: %d invocable, %d private, %d disabled",
                compiled.invocable().size(), compiled.privateCount(), compiled.disabled());
    }

    @Override
    public void shutdown() {
        this.invocable = Collections.emptyMap();
    }

    /**
     * Resolves an invocable layout by key.
     *
     * @param key the layout key
     * @return the layout, or null if no invocable layout exists under the key
     */
    public Layout get(final String key) {
        return invocable.get(key);
    }

    /**
     * Reports whether an invocable layout exists under the key.
     *
     * @param key the layout key
     * @return {@code true} if present
     */
    public boolean exists(final String key) {
        return invocable.containsKey(key);
    }

    /**
     * Returns the number of invocable layouts.
     *
     * @return the invocable layout count
     */
    public int size() {
        return invocable.size();
    }

    /**
     * Returns invocable layout keys in ascending lexical order.
     *
     * @return a sorted, unmodifiable view of the invocable keys
     */
    public Set<String> keys() {
        return Collections.unmodifiableSet(new TreeMap<>(invocable).keySet());
    }
}