package com.pinpop.recommendation.application.port.out;
import java.util.function.Supplier;
public interface RecommendationTransactions {
    <T>T read(Supplier<T> action);
    <T>T write(Supplier<T> action);
}
