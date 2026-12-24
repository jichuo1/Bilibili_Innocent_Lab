// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package aistub.common;

public class CardBasicInfo {
    private final long id;
    private final String uri;
    private final Owner author;

    public CardBasicInfo(long id, String uri, Owner author) {
        this.id = id;
        this.uri = uri;
        this.author = author;
    }

    public long getId() { return id; }
    public String getUri() { return uri; }
    public boolean hasAuthor() { return author != null; }
    public Owner getAuthor() { return author; }
}
