package com.mealplanner.service;

import com.mealplanner.model.Subscription;
import com.mealplanner.model.SubscriptionPlan;

import java.util.Optional;

public interface SubscriptionService {

    Subscription createPendingSubscription(
            String userId,
            String email,
            SubscriptionPlan plan
    );

    void activateSubscription(String subscriptionId);

    void cancelSubscription(String subscriptionId);

    Optional<Subscription> getActiveSubscription(String userId);

    SubscriptionPlan getActivePlan(String userId);

    boolean hasActiveSubscription(String userId);
}
