/*
 * Copyright (C) 2011 eXo Platform SAS.
 *
 * This is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation; either version 2.1 of
 * the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this software; if not, write to the Free
 * Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
 * 02110-1301 USA, or see the FSF site: http://www.fsf.org.
 */
package org.exoplatform.services.jcr.impl.core.query.lucene;

import org.exoplatform.services.rpc.RPCException;
import org.exoplatform.services.rpc.RPCService;
import org.exoplatform.services.rpc.RemoteCommand;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

import java.io.IOException;
import java.io.Serializable;

import javax.jcr.RepositoryException;

/**
 * Filter asks coordinator for the number of documents in it's index. Returns true
 * is it differs with local index.
 * 
 * @author <a href="mailto:nzamosenchuk@exoplatform.com">Nikolay Zamosenchul</a>
 * @version $Id: DocNumberRecoveryFilter.java 34360 2009-07-22 23:58:59Z nzamosenchuk $
 */
public class DocNumberRecoveryFilter extends AbstractRecoveryFilter
{

  private static final Log LOG = ExoLogger.getLogger("exo.jcr.component.core.index.DocNumberRecoveryFilter");

   protected RemoteCommand getDocsNumCommand;

   protected RPCService rpcService;

   /**
    * How long one request to a coordinator for its number of documents waits, in ms. A change of
    * coordinator starts the limit again.
    */
   private static final long QUESTION_TIMEOUT = 30000;

   /**
    * @param searchIndex
    */
   public DocNumberRecoveryFilter(SearchIndex searchIndex)
   {
      super(searchIndex);

      rpcService = context.getRPCService();

      getDocsNumCommand = rpcService.registerCommand(new RemoteCommand()
      {
         public String getId()
         {
            return "org.exoplatform.services.jcr.impl.core.query.lucene.DocNumberRecoveryFilter-getDocNum-"
               + DocNumberRecoveryFilter.this.searchIndex.getWsId() + "-"
               + (DocNumberRecoveryFilter.this.searchIndex.getContext().getParentHandler() == null);
         }

         public Serializable execute(Serializable[] args) throws Throwable
         {
            if (LOG.isDebugEnabled())
               LOG.debug("Trying to get the total amount of documents from the master");
            while (DocNumberRecoveryFilter.this.searchIndex.isSuspended())
            {
               if (LOG.isDebugEnabled())
                  LOG.debug("The index has been suspended, it will wait until it is resumed");
               DocNumberRecoveryFilter.this.searchIndex.waitForResuming();
            }
            // Offline, the index is being built or copied, and empty it isn't built yet, the
            // root node being always indexed: its number of documents isn't an answer. An
            // offline index isn't counted: the count would open a reader on its stale indexes
            if (!DocNumberRecoveryFilter.this.searchIndex.isOnline())
            {
               return null;
            }
            int docsNumber = DocNumberRecoveryFilter.this.searchIndex.getIndex().numDocs();
            // Read after the count too: an index switched off during it wasn't counted whole
            return DocNumberRecoveryFilter.this.searchIndex.isOnline() && docsNumber > 0 ? Integer.valueOf(docsNumber)
               : null;
         }
      });

   }

   /**
   * {@inheritDoc}
   */
   @Override
   public boolean accept() throws RepositoryException
   {
      try
      {
         if (!rpcService.isCoordinator())
         {
            Integer docsNumber = (Integer)rpcService.executeCommandOnCoordinator(getDocsNumCommand, QUESTION_TIMEOUT);
            if (docsNumber == null)
            {
               LOG.warn("The coordinator gives no number of documents, the index of this node is kept");
               return false;
            }
            if (LOG.isDebugEnabled())
               LOG.debug("Remote result received: {} and local is: {}", docsNumber, searchIndex.getIndex().numDocs());
            return docsNumber.intValue() != searchIndex.getIndex().numDocs();
         }
         // if current node is coordinator
         return false;
      }
      catch (SecurityException | RPCException | IOException e)
      {
         // An index is not replaced, nor a start failed, because a count is unknown
         LOG.warn("The number of documents of the coordinator can't be compared, the index of this node is kept", e);
         return false;
      }
   }

   @Override
   public void close()
   {
      rpcService.unregisterCommand(getDocsNumCommand);
      super.close();
   }

}
