package com.pinpop.placeimage.bootstrap.database;

import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import com.pinpop.placeimage.application.port.in.CollectNeutralPlaceImagesUseCase;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** URL-free short transactions with wall-clock timeout including connection checkout and commit. */
public final class NeutralImageTransactions {
    private final PlatformTransactionManager manager;
    private final Semaphore capacity=new Semaphore(1);
    public NeutralImageTransactions(PlatformTransactionManager manager){this.manager=manager;}
    public <T>T run(Duration remaining,Supplier<T> action) {
        if(remaining.compareTo(Duration.ofSeconds(1))<0||Thread.currentThread().isInterrupted())throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
        long allowance=Math.min(remaining.toNanos(),TimeUnit.SECONDS.toNanos(2)),deadline=System.nanoTime()+allowance;
        if(!capacity.tryAcquire())throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
        var started=new AtomicBoolean();
        var task=new FutureTask<T>(()->{
            started.set(true);
            try {
                check(deadline);var tx=new TransactionTemplate(manager);tx.setTimeout((int)TimeUnit.NANOSECONDS.toSeconds(allowance));
                tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                T result=tx.execute(status->{check(deadline);T value=action.get();check(deadline);return value;});
                check(deadline);return result;
            } finally {capacity.release();}
        });
        Thread.ofVirtual().start(()->{try{task.run();}finally{if(!started.get())capacity.release();}});
        try{return task.get(Math.max(1,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);}
        catch(TimeoutException timeout){task.cancel(true);throw new ImageFailure(ImageFailure.Reason.TIMEOUT);}
        catch(InterruptedException interrupted){task.cancel(true);Thread.currentThread().interrupt();throw new ImageFailure(ImageFailure.Reason.CANCELLED);}
        catch(ExecutionException failed){
            if(failed.getCause() instanceof CollectNeutralPlaceImagesUseCase.Stop stop)throw new CollectNeutralPlaceImagesUseCase.Stop(stop.reason());
            if(failed.getCause() instanceof ImageFailure known)throw new ImageFailure(known.reason());
            throw new ImageFailure(ImageFailure.Reason.PERSISTENCE);
        }
    }
    private static void check(long deadline){if(Thread.currentThread().isInterrupted()||System.nanoTime()>=deadline)throw new ImageFailure(ImageFailure.Reason.TIMEOUT);}
}
