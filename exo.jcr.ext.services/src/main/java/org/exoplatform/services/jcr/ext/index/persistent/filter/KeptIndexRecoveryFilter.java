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
package org.exoplatform.services.jcr.ext.index.persistent.filter;

import java.io.Serializable;
import java.util.concurrent.TimeUnit;

import javax.jcr.RepositoryException;

import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingService;
import org.exoplatform.services.jcr.impl.core.query.lucene.DocNumberRecoveryFilter;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

/**
 * Never replaces an index at its opening, whatever its document count: what it
 * lacks comes from the indexing queue. The engine's document count command stays
 * registered, for the other servers to ask; the two counts are compared and
 * logged once the queue is applied
 */
public class KeptIndexRecoveryFilter extends DocNumberRecoveryFilter {

  /**
   * How long the coordinator is waited for: the cluster's default timeout waits
   * without limit
   */
  public static final long COORDINATOR_ANSWER_MILLIS = TimeUnit.SECONDS.toMillis(30);

  private static final Log LOG                       = ExoLogger.getLogger(KeptIndexRecoveryFilter.class);

  public KeptIndexRecoveryFilter(SearchIndex searchIndex) {
    super(searchIndex);
  }

  @Override
  public boolean accept() throws RepositoryException {
    try {
      JCRIndexingService service = (JCRIndexingService) context.getContainer().getComponent(JCRIndexingService.class);
      service.runAfterTheNextCompletePass(this::compareWithTheCoordinator);
    } catch (RuntimeException e) {
      LOG.debug("The index {} is not compared with the coordinator's", context.getIndexDirectory(), e);
    }
    return false;
  }

  private void compareWithTheCoordinator() {
    try {
      if (rpcService.isCoordinator()) {
        return;
      }
      Object answer = rpcService.executeCommandOnCoordinator(getDocsNumCommand, COORDINATOR_ANSWER_MILLIS);
      Object own = getDocsNumCommand.execute(new Serializable[0]);
      if (answer instanceof Integer coordinators && own instanceof Integer documents && !coordinators.equals(documents)) {
        // A new index is advised only when it would give this server more
        String advice = "";
        if (documents < coordinators) {
          String outcome = SearchIndex.INDEX_RECOVERY_MODE_FROM_COORDINATOR.equals(searchIndex.getIndexRecoveryMode()) ?
              "to copy the coordinator's index" : "to index the repository again";
          advice = ": if a later start says so again, stop this server, remove this folder and start it, " + outcome;
        }
        LOG.warn("The index {} holds {} documents, the coordinator's {}. Documents being written make them differ for a moment{}",
                 context.getIndexDirectory(),
                 documents,
                 coordinators,
                 advice);
      }
    } catch (Throwable e) { // NOSONAR the command declares it
      LOG.debug("The index {} could not be compared with the coordinator's", context.getIndexDirectory(), e);
    }
  }
}
