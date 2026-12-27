/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program. If not, see http://www.gnu.org/licenses/ .
 */
package org.exoplatform.services.jcr.ext.index.persistent.entity;

import java.util.Calendar;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.NamedQuery;
import jakarta.persistence.Table;

/**
 * The one row that says how far the indexing queue was purged: the greatest id
 * and the date of the newest operation a purge removed. An index that does not
 * hold the queue up to that id lacks operations. Updating the row also locks
 * it: a purge, and whatever it must not run beside, take that lock first.
 */
@Entity(name = "JCRIndexingPurge")
@Table(name = "JCR_INDEXING_PURGE")
@NamedQuery(
  name = "JCRIndexingPurge.lock",
  query = "UPDATE JCRIndexingPurge purge SET purge.purgedUpToId = purge.purgedUpToId WHERE purge.id = :id"
)
public class JCRIndexPurgeEntity {

  public static final long ROW_ID = 1;

  @Id
  @Column(name = "ID")
  private long             id     = ROW_ID;

  @Column(name = "PURGED_UP_TO_ID", nullable = false)
  private long             purgedUpToId;

  @Column(name = "PURGED_UP_TO")
  private Calendar         purgedUpTo;

  public long getPurgedUpToId() {
    return purgedUpToId;
  }

  public void setPurgedUpToId(long purgedUpToId) {
    this.purgedUpToId = purgedUpToId;
  }

  public Calendar getPurgedUpTo() {
    return purgedUpTo;
  }

  public void setPurgedUpTo(Calendar purgedUpTo) {
    this.purgedUpTo = purgedUpTo;
  }
}
