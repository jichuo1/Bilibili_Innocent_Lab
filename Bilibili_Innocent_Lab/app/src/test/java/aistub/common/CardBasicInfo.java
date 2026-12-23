// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
