package org.synergyst.minutiae.lang.verify;

import org.synergyst.minutiae.annotation.AnnotationCatalog;
import org.synergyst.minutiae.annotation.AnnotationMatrix;
import org.synergyst.minutiae.layout.Layout;

import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;

/**
 * The enforcement facts sanction descriptors are verified against.
 *
 * <p>The catalogue is always present: it is code-defined and decides annotation existence and parameter validity. The matrix, the grants, the limitation periods, and the layouts depend on the deployment; when one is absent the checks that need it are skipped, which is the posture of a compilation outside a running server.
 *
 * <p>The layouts are the last fact to become known: they are assembled from the layout file and from the definitions units stamp. A unit is therefore verified without them first, and its layout uses are checked through a context that carries them.
 *
 * @param catalog    the annotation catalogue
 * @param matrix     the annotation relationship matrix, or null to skip relationship checks
 * @param grants     the permission predicate of the system actor, or null to skip grant checks
 * @param limitation the limitation period of a rule identifier in milliseconds, zero for none; null to skip limitation checks
 * @param layouts    resolves an invocable layout by key, yielding null for an unknown key; null to skip the checks against layouts
 */
public record VerifyContext(AnnotationCatalog catalog, AnnotationMatrix matrix, Predicate<String> grants,
                            ToLongFunction<String> limitation, Function<String, Layout> layouts) {

    private static final VerifyContext STANDALONE =
            new VerifyContext(AnnotationCatalog.builtIn(), null, null, null, null);

    public VerifyContext {
        Objects.requireNonNull(catalog, "catalog");
    }

    /**
     * Creates a context without limitation periods and without layouts.
     *
     * @param catalog the annotation catalogue
     * @param matrix  the annotation relationship matrix, or null
     * @param grants  the permission predicate of the system actor, or null
     */
    public VerifyContext(final AnnotationCatalog catalog, final AnnotationMatrix matrix,
                         final Predicate<String> grants) {
        this(catalog, matrix, grants, null, null);
    }

    /**
     * Creates a context without layouts.
     *
     * @param catalog    the annotation catalogue
     * @param matrix     the annotation relationship matrix, or null
     * @param grants     the permission predicate of the system actor, or null
     * @param limitation the limitation period of a rule identifier in milliseconds, or null
     */
    public VerifyContext(final AnnotationCatalog catalog, final AnnotationMatrix matrix,
                         final Predicate<String> grants, final ToLongFunction<String> limitation) {
        this(catalog, matrix, grants, limitation, null);
    }

    /**
     * Returns a copy of this context carrying a layout lookup.
     *
     * @param lookup resolves an invocable layout by key, or null for none
     * @return the copy
     */
    public VerifyContext withLayouts(final Function<String, Layout> lookup) {
        return new VerifyContext(catalog, matrix, grants, limitation, lookup);
    }

    /**
     * Returns the context of a compilation outside a running server: the built-in catalogue and nothing else.
     *
     * @return the standalone context
     */
    public static VerifyContext standalone() {
        return STANDALONE;
    }
}