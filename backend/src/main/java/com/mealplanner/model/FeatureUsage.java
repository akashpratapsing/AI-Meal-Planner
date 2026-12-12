package com.mealplanner.model;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Document(collection = "feature_usage")
@CompoundIndexes({
        @CompoundIndex(name = "user_feat_date_idx", def = "{'userId': 1, 'feature': 1, 'usageDate': 1}"),
        @CompoundIndex(name = "user_feat_month_idx", def = "{'userId': 1, 'feature': 1, 'usageMonth': 1}")
})
@Data
public class FeatureUsage {

    @Id
    private String id;

    private String userId;
    private Feature feature;

    // counters
    private int count;

    // reset boundaries
    private LocalDate usageDate;    // for daily limits
    private String usageMonth;   // for monthly limits

    private LocalDateTime updatedAt;
}
