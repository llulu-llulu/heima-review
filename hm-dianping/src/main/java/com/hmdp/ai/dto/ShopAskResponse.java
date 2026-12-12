package com.hmdp.ai.dto;

import com.hmdp.entity.Shop;
import lombok.Data;

import java.util.List;
import java.util.Map;

@Data
public class ShopAskResponse {
    private String answer;
    private List<Shop> recommendedShops;
    private List<String> references;
    private Map<String, String> evidence;
    private Double confidence;
    private Boolean needMoreInfo;
}
