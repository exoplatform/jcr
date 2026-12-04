/**
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation; either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, see<http://www.gnu.org/licenses/>.
*/
package org.exoplatform.services.jcr.impl.core.query;

import java.io.InputStream;
import java.util.Calendar;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;

import org.exoplatform.services.document.DocumentReaderService;
import org.exoplatform.services.document.impl.tika.TikaDocumentReader;
import org.exoplatform.services.document.tika.TikaReachableTypes;
import org.exoplatform.services.jcr.impl.core.NodeImpl;
import org.exoplatform.services.jcr.impl.core.query.lucene.FieldNames;
import org.exoplatform.services.jcr.impl.core.query.lucene.Util;

/**
 * Indexes, through the JCR search index, a file of each content type that only
 * Tika serves: the index extracts the text of the binary with the platform's
 * reader service ({@code NodeIndexer}) and its tika-config.xml, then the text
 * is found in the full-text index.
 */
public class TestTikaReachableTypesIndexing extends BaseQueryTest
{
   public void testSvg() throws Exception
   {
      assertIndexed(TikaReachableTypes.SVG, "svgtext", "svgtitle", "svgdesc");
   }

   public void testVisio() throws Exception
   {
      assertIndexed(TikaReachableTypes.VISIO, "visio");
   }

   public void testXlsbIsIndexedWithoutText() throws Exception
   {
      assertIndexed(TikaReachableTypes.XLSB);
   }

   public void testOleSpreadsheet() throws Exception
   {
      assertIndexed(TikaReachableTypes.MSOFFICE, "msoffice", "alpha");
   }

   public void testOoxmlSpreadsheetTemplate() throws Exception
   {
      assertIndexed(TikaReachableTypes.XLTX, "xltxcell", "alpha");
   }

   public void testOoxmlMacroEnabledSpreadsheet() throws Exception
   {
      assertIndexed(TikaReachableTypes.XLSM, "xlsmcell", "beta");
   }

   public void testOoxmlPresentationTemplate() throws Exception
   {
      assertIndexed(TikaReachableTypes.POTX, "heading", "body");
   }

   public void testOpenDocumentTextTemplate() throws Exception
   {
      assertIndexed(TikaReachableTypes.OTT, "ottparagraph");
   }

   public void testOpenDocumentSpreadsheetTemplate() throws Exception
   {
      assertIndexed(TikaReachableTypes.OTS, "otscell");
   }

   public void testImages() throws Exception
   {
      assertIndexed(TikaReachableTypes.PNG);
      assertIndexed(TikaReachableTypes.JPEG);
      assertIndexed(TikaReachableTypes.GIF);
      assertIndexed(TikaReachableTypes.BMP);
      assertIndexed(TikaReachableTypes.TIFF);
   }

   public void testJavaClass() throws Exception
   {
      assertIndexed(TikaReachableTypes.JAVA_CLASS, "greeting", "synchronized");
   }

   public void testMp3() throws Exception
   {
      assertIndexed(TikaReachableTypes.MP3, "mp3title", "mp3artist", "mp3album");
   }

   public void testMidi() throws Exception
   {
      assertIndexed(TikaReachableTypes.MIDI, "miditrack", "remark");
   }

   public void testAudio() throws Exception
   {
      assertIndexed(TikaReachableTypes.WAV);
      assertIndexed(TikaReachableTypes.AU);
      assertIndexed(TikaReachableTypes.AIFF);
   }

   public void testRtf() throws Exception
   {
      assertIndexed(TikaReachableTypes.RTF, "rtfsample");
   }

   public void testTextRtf() throws Exception
   {
      assertIndexed(TikaReachableTypes.TEXT_RTF, "rtfsample");
   }

   public void testCsv() throws Exception
   {
      assertIndexed(TikaReachableTypes.CSV, "csvalpha");
   }

   public void testTsv() throws Exception
   {
      assertIndexed(TikaReachableTypes.TSV, "tsvalpha");
   }

   /**
    * Saves a file holding the fixture, then checks it is indexed and that each
    * given term of its text finds this file, and only this one, in the full-text index.
    */
   private void assertIndexed(TikaReachableTypes type, String... textTerms) throws Exception
   {
      String mimeType = type.getMimeType();
      DocumentReaderService extractor =
         (DocumentReaderService)session.getContainer().getComponentInstanceOfType(DocumentReaderService.class);
      assertTrue(mimeType + " is expected to be served by Tika",
                 extractor.getDocumentReader(mimeType) instanceof TikaDocumentReader);

      NodeImpl file = (NodeImpl)root.addNode(type.name().toLowerCase() + "File", "nt:file");
      NodeImpl content = (NodeImpl)file.addNode("jcr:content", "nt:resource");
      content.setProperty("jcr:mimeType", mimeType);
      content.setProperty("jcr:lastModified", Calendar.getInstance());
      try (InputStream is = type.openStream())
      {
         content.setProperty("jcr:data", is);
         root.save();
      }

      ScoreDoc doc = getDocument(content.getInternalIdentifier(), false);
      assertNotNull(mimeType + " is not indexed", doc);

      IndexReader reader = defaultSearchIndex.getIndexReader();
      try
      {
         IndexSearcher searcher = new IndexSearcher(reader);
         for (String term : textTerms)
         {
            TopDocs topDocs = searcher.search(new TermQuery(new Term(FieldNames.FULLTEXT, term)), null, Integer.MAX_VALUE);
            assertEquals(mimeType + ": hits of '" + term + "'", 1, topDocs.totalHits);
         }
         searcher.close();
      }
      finally
      {
         Util.closeOrRelease(reader);
      }
   }
}
