package com.mealplanner.service.impl;

import com.mealplanner.config.PlanFeatureConfig;
import com.mealplanner.model.Feature;
import com.mealplanner.model.SubscriptionPlan;
import com.mealplanner.service.SubscriptionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SubscriptionAccessService {

    private final SubscriptionService subscriptionService;
    private final PlanFeatureConfig planFeatureConfig;

    public boolean hasFeature(String userId, Feature feature) {
        SubscriptionPlan plan = subscriptionService.getActivePlan(userId);

        return planFeatureConfig
                .getFeatures(plan)
                .contains(feature);
    }
}
