package com.pinpop.extractionjob.benchmark.comparison;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;
import com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter;

/** Test-runtime observation only: every original task and its interrupt/result semantics are retained. */
final class ComparisonObservedExecutor extends AbstractExecutorService {
    private final ExecutorService original;
    private final ComparisonInvocation invocations;
    private ComparisonObservedExecutor(ExecutorService original,ComparisonInvocation invocations){this.original=Objects.requireNonNull(original);this.invocations=invocations;}
    static void install(JdbcSourceContextCacheAdapter cache,ComparisonInvocation invocations){
        try{
            Field field=JdbcSourceContextCacheAdapter.class.getDeclaredField("checkoutExecutor");
            if(field.getType()!=ExecutorService.class||cache.getClass()!=JdbcSourceContextCacheAdapter.class)throw new IllegalStateException();
            field.setAccessible(true);Object value=field.get(cache);
            if(!(value instanceof ExecutorService original)||original.isShutdown()||value instanceof ComparisonObservedExecutor)throw new IllegalStateException();
            var observed=new ComparisonObservedExecutor(original,invocations);field.set(cache,observed);
            if(field.get(cache)!=observed)throw new IllegalStateException();
        }catch(ReflectiveOperationException|RuntimeException failure){throw new IllegalStateException("comparison cache executor identity unconfirmed");}
    }
    @Override public void execute(Runnable task){
        Objects.requireNonNull(task);var token=invocations.optionalThread();invocations.dbEnqueued(token);
        Runnable observed=()->{try(var scope=invocations.bindTask(token)){task.run();}
            catch(RuntimeException|Error failure){invocations.uncertain(token);throw failure;}
            catch(Exception failure){invocations.uncertain(token);throw new IllegalStateException("comparison task scope failed");}
            finally{invocations.dbFinished(token);}};
        try{original.execute(observed);}catch(RuntimeException|Error rejected){invocations.dbFinished(token);throw rejected;}
    }
    @Override public void shutdown(){original.shutdown();}
    // Returned queued tasks have not run their finally; keep their evidence pending and fail closed.
    @Override public List<Runnable> shutdownNow(){return original.shutdownNow();}
    @Override public boolean isShutdown(){return original.isShutdown();}
    @Override public boolean isTerminated(){return original.isTerminated();}
    @Override public boolean awaitTermination(long timeout,TimeUnit unit)throws InterruptedException{return original.awaitTermination(timeout,unit);}
}
