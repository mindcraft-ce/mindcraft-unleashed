package org.mindcraftce.mindcraftUnleashed.mixin;

import com.mojang.datafixers.DSL;
import com.mojang.datafixers.DataFixer;
import com.mojang.datafixers.DataFixerBuilder;
import net.minecraft.SharedConstants;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.filefix.FileFixerUpper;
import org.mindcraftce.mindcraftUnleashed.client.opt.LazyDataFixer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Defers DataFixerUpper and FileFixerUpper construction and rule optimization
 * until an actual data migration or schema lookup is requested.
 */
@Mixin(DataFixers.class)
public abstract class DataFixersMixin {
    @Unique
    private static volatile DataFixerBuilder.Result mindcraftUnleashed$realResult;
    @Unique
    private static volatile FileFixerUpper mindcraftUnleashed$realFileFixer;
    @Unique
    private static volatile DataFixer mindcraftUnleashed$lazyFixer;

    @Shadow
    private static void addFixers(DataFixerBuilder builder, FileFixerUpper.Builder fileBuilder) {
        throw new AssertionError();
    }

    @Unique
    private static DataFixerBuilder.Result mindcraftUnleashed$ensureBuilt() {
        DataFixerBuilder.Result result = mindcraftUnleashed$realResult;
        if (result != null) {
            return result;
        }
        synchronized (DataFixers.class) {
            result = mindcraftUnleashed$realResult;
            if (result != null) {
                return result;
            }
            int version = SharedConstants.getCurrentVersion().dataVersion().version();
            DataFixerBuilder builder = new DataFixerBuilder(version);
            FileFixerUpper.Builder fileBuilder = new FileFixerUpper.Builder(version);
            addFixers(builder, fileBuilder);
            result = builder.build();
            mindcraftUnleashed$realFileFixer = fileBuilder.build(result);
            mindcraftUnleashed$realResult = result;
            return result;
        }
    }

    @Unique
    private static DataFixer mindcraftUnleashed$realFixer() {
        return mindcraftUnleashed$ensureBuilt().fixer();
    }

    @Redirect(
        method = "<clinit>",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/util/datafix/DataFixers;addFixers(Lcom/mojang/datafixers/DataFixerBuilder;Lnet/minecraft/util/filefix/FileFixerUpper$Builder;)V"
        )
    )
    private static void mindcraftUnleashed$deferAddFixers(DataFixerBuilder builder, FileFixerUpper.Builder fileBuilder) {
        // Leave eager static builders empty; mindcraftUnleashed$ensureBuilt() populates them on demand.
    }

    @Inject(method = "getDataFixer", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$getLazyDataFixer(CallbackInfoReturnable<DataFixer> cir) {
        DataFixer lazy = mindcraftUnleashed$lazyFixer;
        if (lazy == null) {
            lazy = new LazyDataFixer(DataFixersMixin::mindcraftUnleashed$realFixer);
            mindcraftUnleashed$lazyFixer = lazy;
        }
        cir.setReturnValue(lazy);
    }

    @Inject(method = "getFileFixer", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$getLazyFileFixer(CallbackInfoReturnable<FileFixerUpper> cir) {
        mindcraftUnleashed$ensureBuilt();
        cir.setReturnValue(mindcraftUnleashed$realFileFixer);
    }

    @Inject(method = "optimize", at = @At("HEAD"), cancellable = true)
    private static void mindcraftUnleashed$skipEagerOptimize(Set<DSL.TypeReference> types, CallbackInfoReturnable<CompletableFuture<?>> cir) {
        cir.setReturnValue(CompletableFuture.completedFuture(null));
    }
}
