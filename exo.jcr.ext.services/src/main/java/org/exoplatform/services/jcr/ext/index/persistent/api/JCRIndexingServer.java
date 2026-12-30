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
package org.exoplatform.services.jcr.ext.index.persistent.api;

/**
 * What the queue knows of a cluster node that reads it, stored as a setting
 * under the node's name
 *
 * @param lastPass the start of its last complete pass over the queue, null when
 *          none was saved; kept as it was while its index lacks operations
 * @param seen the last time it was seen: its start, its hourly write, its stop,
 *          or, for a node known by its marks only, the time a purge first found
 *          it
 * @param dropped true once the purge no longer waits for it
 * @param applied the greatest operation id its status file held at its last
 *          write, null when none
 * @param missingUpTo null unless its index lacks operations purged from the
 *          queue, which no copy of a complete index replaced yet: the date of
 *          the last one
 */
public record JCRIndexingServer(Long lastPass, long seen, boolean dropped, Long applied, Long missingUpTo) {

  private static final String SEPARATOR = "|";

  /**
   * @return this node, no longer waited for by the purge
   */
  public JCRIndexingServer drop() {
    return new JCRIndexingServer(lastPass, seen, true, applied, missingUpTo);
  }

  public String toValue() {
    return text(lastPass) + SEPARATOR + seen + SEPARATOR + dropped + SEPARATOR + text(applied) + SEPARATOR + text(missingUpTo);
  }

  public static JCRIndexingServer of(String value) {
    String[] parts = value.split("\\" + SEPARATOR, -1);
    return new JCRIndexingServer(number(parts[0]),
                                 Long.parseLong(parts[1]),
                                 Boolean.parseBoolean(parts[2]),
                                 number(parts[3]),
                                 number(parts[4]));
  }

  private static String text(Long number) {
    return number == null ? "" : number.toString();
  }

  private static Long number(String text) {
    return text.isEmpty() ? null : Long.valueOf(text);
  }
}
