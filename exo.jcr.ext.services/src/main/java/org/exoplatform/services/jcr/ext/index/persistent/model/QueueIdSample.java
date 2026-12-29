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
package org.exoplatform.services.jcr.ext.index.persistent.model;

/**
 * The greatest id of the indexing queue as this node read it
 *
 * @param nanoTime the node's monotonic time when it read the id, as given by
 *          {@link System#nanoTime()}
 * @param queueId the greatest operation id of the queue at that time, 0 when
 *          the queue was empty
 */
public record QueueIdSample(long nanoTime, long queueId) {
}
