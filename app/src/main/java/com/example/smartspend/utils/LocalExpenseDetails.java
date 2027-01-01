package com.example.smartspend.utils;

import android.content.Context;
import android.content.SharedPreferences;
import com.example.smartspend.models.SpendTransaction;

/** Separate from login preferences so signing out and back in retains this student's notes. */
public final class LocalExpenseDetails {
    private final SharedPreferences store;
    public LocalExpenseDetails(Context context,String uid) {
        store=context.getSharedPreferences("expenseDetails_"+Constants.DEMO_RUN+"_"+uid,Context.MODE_PRIVATE);
    }
    public void put(String id,String note,String category) {
        if(id==null || id.isEmpty()) return;
        SharedPreferences.Editor edit=store.edit();
        if(!note.isEmpty()) edit.putString("note_"+id,note);
        if(category!=null) edit.putString("category_"+id,category);
        edit.apply();
    }
    public void forget(String id) {
        store.edit().remove("note_"+id).remove("category_"+id).apply();
    }
    public String category(String id,String fallback) {
        return store.getString("category_"+id,fallback);
    }
    public void restore(String id,SpendTransaction item) {
        item.setDescription(store.getString("note_"+id,item.getDescription()));
        item.setCategory(category(id,item.getCategory()));
    }
}
