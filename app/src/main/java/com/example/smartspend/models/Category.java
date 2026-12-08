package com.example.smartspend.models;

import com.example.smartspend.R;
import java.util.ArrayList;
import java.util.List;

public class Category {
    private String name;
    private int iconResId;
    private int colorResId;
    private double spentAmount;

    public Category(String name, int iconResId, int colorResId) {
        this.name = name;
        this.iconResId = iconResId;
        this.colorResId = colorResId;
        this.spentAmount = 0.0;
    }

    public String getName() {
        return name;
    }

    public int getIconResId() {
        return iconResId;
    }

    public int getColorResId() {
        return colorResId;
    }

    public double getSpentAmount() {
        return spentAmount;
    }

    public void setSpentAmount(double spentAmount) {
        this.spentAmount = spentAmount;
    }

    public static List<Category> getDefaultCategories() {
        List<Category> list = new ArrayList<>();
        list.add(new Category("Food", R.drawable.ic_food, R.color.cat_food));
        list.add(new Category("Shopping", R.drawable.ic_shopping, R.color.cat_shopping));
        list.add(new Category("Travel", R.drawable.ic_travel, R.color.cat_travel));
        list.add(new Category("Education", R.drawable.ic_education, R.color.cat_education));
        list.add(new Category("Entertainment", R.drawable.ic_entertainment, R.color.cat_entertainment));
        list.add(new Category("Other", R.drawable.ic_other, R.color.cat_other));
        return list;
    }

    public static int getCategoryIcon(String categoryName) {
        if (categoryName == null) return R.drawable.ic_other;
        switch (categoryName.toLowerCase()) {
            case "food": return R.drawable.ic_food;
            case "shopping": return R.drawable.ic_shopping;
            case "travel": return R.drawable.ic_travel;
            case "education": return R.drawable.ic_education;
            case "entertainment": return R.drawable.ic_entertainment;
            default: return R.drawable.ic_other;
        }
    }

    public static int getCategoryColor(String categoryName) {
        if (categoryName == null) return R.color.cat_other;
        switch (categoryName.toLowerCase()) {
            case "food": return R.color.cat_food;
            case "shopping": return R.color.cat_shopping;
            case "travel": return R.color.cat_travel;
            case "education": return R.color.cat_education;
            case "entertainment": return R.color.cat_entertainment;
            default: return R.color.cat_other;
        }
    }
}
