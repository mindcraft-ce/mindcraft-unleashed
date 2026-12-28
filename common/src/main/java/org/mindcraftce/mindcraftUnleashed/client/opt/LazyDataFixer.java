package org.mindcraftce.mindcraftUnleashed.client.opt;

import com.mojang.datafixers.DSL;
import com.mojang.datafixers.DataFixer;
import com.mojang.datafixers.schemas.Schema;
import com.mojang.serialization.Dynamic;

import java.util.function.Supplier;

/**
 * Lazy {@link DataFixer} proxy that short-circuits no-op updates
 * ({@code version >= newVersion}) and initializes the real DataFixerUpper
 * graph only when a migration or schema lookup is actually needed.
 */
public final class LazyDataFixer implements DataFixer {
    private final Supplier<DataFixer> realSupplier;

    public LazyDataFixer(Supplier<DataFixer> realSupplier) {
        this.realSupplier = realSupplier;
    }

    @Override
    public <T> Dynamic<T> update(DSL.TypeReference type, Dynamic<T> input, int version, int newVersion) {
        if (version >= newVersion) {
            return input;
        }
        return realSupplier.get().update(type, input, version, newVersion);
    }

    @Override
    public Schema getSchema(int key) {
        return realSupplier.get().getSchema(key);
    }
}
