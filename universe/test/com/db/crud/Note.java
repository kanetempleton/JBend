package com.db.crud;

/** The record from the CRUD documentation. */
public class Note extends CRUDObject {
    private String title, body;

    public Note(CRUDHandler h, String id, String title, String body) {
        super(h, id);
        this.title = title;
        this.body = body;
    }

    public String title() { return title; }
    public String body() { return body; }
    public void setTitle(String t) { title = t; }
}
