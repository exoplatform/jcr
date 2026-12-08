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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.exoplatform.commons.utils.QName;
import org.exoplatform.services.document.AdvancedDocumentReader;
import org.exoplatform.services.document.DocumentReadException;
import org.exoplatform.services.document.DocumentReader;
import org.exoplatform.services.document.DocumentReaderService;
import org.exoplatform.services.document.impl.tika.TikaDocumentReader;
import org.exoplatform.services.document.tika.TikaReachableTypes;
import org.exoplatform.services.jcr.JcrImplBaseTest;

/**
 * Extracts, with the platform's reader service and its tika-config.xml, a
 * file of each content type that only Tika serves: the text and the Dublin
 * Core properties the reader returns.
 */
public class TestTikaReachableTypesExtraction extends JcrImplBaseTest
{
   private DocumentReaderService service;

   public void setUp() throws Exception
   {
      super.setUp();
      service = session.getContainer().getComponentInstanceOfType(DocumentReaderService.class);
   }

   public void testSvg() throws Exception
   {
      assertExtraction(TikaReachableTypes.SVG,
                       " \n   Svgtitle quarterly diagram\n   Svgdesc describes the picture\n"
                          + "      Svgcreator Doe Svgsubject\n   Svgtext hello vector\n\n",
                       props("creator", "Svgcreator Doe", "subject", "Svgsubject"));
   }

   public void testVisio() throws Exception
   {
      assertExtraction(TikaReachableTypes.VISIO,
                       "My\n\nfirst test\n\nwith visio\n\n",
                       props("contributor", "Aymen", "date", "2012-12-18T11:36:21Z"));
   }

   public void testXlsbIsNotExtracted() throws Exception
   {
      DocumentReader reader = service.getDocumentReader(TikaReachableTypes.XLSB.getMimeType());
      assertTrue(reader instanceof TikaDocumentReader);
      try (InputStream is = TikaReachableTypes.XLSB.openStream())
      {
         reader.getContentAsText(is);
         fail("The binary Excel workbook is not expected to be read by the Office parser");
      }
      catch (DocumentReadException e)
      {
         // expected
      }
   }

   public void testOleSpreadsheet() throws Exception
   {
      assertExtraction(TikaReachableTypes.MSOFFICE,
                       "Sheet1\n\tMsoffice cell alpha\tMsoffice cell beta\n\n\n",
                       props("contributor", "Msofficeeditor", "creator", "Msofficecreator",
                             "date", "2021-02-03T04:05:06Z", "description", "Msofficedescription",
                             "subject", "Msofficesubject", "title", "Msofficetitle"));
   }

   public void testOoxmlSpreadsheetTemplate() throws Exception
   {
      assertExtraction(TikaReachableTypes.XLTX,
                       "Sheet1\n\tXltxcell alpha\tXltxcell beta\n\n\n",
                       props("contributor", "Xltxeditor", "creator", "Xltxcreator", "date", "2021-02-03T04:05:06Z",
                             "description", "Xltxdescription", "subject", "Xltxsubject", "title", "Xltxtitle"));
   }

   public void testOoxmlMacroEnabledSpreadsheet() throws Exception
   {
      assertExtraction(TikaReachableTypes.XLSM,
                       "Sheet1\n\tXlsmcell alpha\tXlsmcell beta\n\n\n",
                       props("contributor", "Xlsmeditor", "creator", "Xlsmcreator", "date", "2021-02-03T04:05:06Z",
                             "description", "Xlsmdescription", "subject", "Xlsmsubject", "title", "Xlsmtitle"));
   }

   public void testOoxmlPresentationTemplate() throws Exception
   {
      assertExtraction(TikaReachableTypes.POTX,
                       "Potx slide heading\nPotx slide body\n\n\n",
                       props("contributor", "Potxeditor", "creator", "Potxcreator", "date", "2011-08-01T06:04:30Z",
                             "description", "Potxdescription", "publisher", "", "subject", "Potxsubject",
                             "title", "Potxtitle"));
   }

   public void testOpenDocumentTextTemplate() throws Exception
   {
      assertExtraction(TikaReachableTypes.OTT,
                       "Ottparagraph one\nOttparagraph two\n",
                       props("creator", "Otteditor", "date", "2021-02-03T04:05:06Z", "description", "Ottdescription",
                             "subject", "Ottsubject", "title", "Otttitle"));
   }

   public void testOpenDocumentSpreadsheetTemplate() throws Exception
   {
      assertExtraction(TikaReachableTypes.OTS,
                       "\tOtscell one\n\tOtscell two\n\n\n",
                       props("creator", "Otseditor", "date", "2021-02-03T04:05:06Z", "description", "Otsdescription",
                             "subject", "Otssubject", "title", "Otstitle"));
   }

   public void testOoxmlPartWithExternalEntityResolvesToNothing() throws Exception
   {
      Path secret = Files.createTempFile("tika-secret", ".txt");
      try
      {
         Files.writeString(secret, "SECRETVALUE");
         String text = readMacroEnabledSpreadsheet("<!DOCTYPE foo [<!ELEMENT foo ANY ><!ENTITY xxe SYSTEM \""
            + secret.toUri() + "\">]>", "&xxe;");
         assertTrue("The cell text is read: " + text, text.contains("Xlsmcell alpha"));
         assertFalse("The external entity resolves to nothing: " + text, text.contains("SECRETVALUE"));
      }
      finally
      {
         Files.deleteIfExists(secret);
      }
   }

   public void testOoxmlPartWithInternalEntityIsExpanded() throws Exception
   {
      String text = readMacroEnabledSpreadsheet("<!DOCTYPE foo [<!ENTITY one \"ENTITYVALUE\">]>", "&one;");
      assertTrue("The internal entity is expanded: " + text, text.contains("Xlsmcell alphaENTITYVALUE"));
   }

   public void testOoxmlPartNeedingMoreExpansionsThanAllowedIsLeftOut() throws Exception
   {
      StringBuilder doctype = new StringBuilder("<!DOCTYPE lolz [<!ENTITY xee \"xee\">");
      for (int i = 1; i <= 6; i++)
      {
         doctype.append("<!ENTITY xee").append(i).append(" \"").append(("&xee" + (i == 1 ? "" : i - 1) + ";").repeat(10))
                .append("\">");
      }
      doctype.append("]>");
      String text = readMacroEnabledSpreadsheet(doctype.toString(), "&xee6;");
      assertTrue("The workbook is read: " + text, text.contains("Sheet1"));
      assertFalse("The part that declares the expansions is left out: " + text, text.contains("Xlsmcell"));
      assertFalse("The expansions are bounded: " + text, text.contains("xeexee"));
   }

   private String readMacroEnabledSpreadsheet(String doctype, String entityReference) throws Exception
   {
      String sheet = "xl/worksheets/sheet1.xml";
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      try (InputStream is = TikaReachableTypes.XLSM.openStream();
           ZipInputStream zin = new ZipInputStream(is);
           ZipOutputStream zout = new ZipOutputStream(out))
      {
         ZipEntry entry;
         while ((entry = zin.getNextEntry()) != null)
         {
            byte[] content = zin.readAllBytes();
            if (sheet.equals(entry.getName()))
            {
               String xml = new String(content, StandardCharsets.UTF_8);
               xml = xml.replace("<worksheet", doctype + "<worksheet")
                        .replace("<t>Xlsmcell alpha", "<t>Xlsmcell alpha" + entityReference);
               content = xml.getBytes(StandardCharsets.UTF_8);
            }
            zout.putNextEntry(new ZipEntry(entry.getName()));
            zout.write(content);
            zout.closeEntry();
         }
      }
      DocumentReader reader = service.getDocumentReader(TikaReachableTypes.XLSM.getMimeType());
      assertTrue(reader instanceof TikaDocumentReader);
      return reader.getContentAsText(new ByteArrayInputStream(out.toByteArray()));
   }

   public void testImages() throws Exception
   {
      assertExtraction(TikaReachableTypes.PNG, "", props());
      assertExtraction(TikaReachableTypes.JPEG, "", props());
      assertExtraction(TikaReachableTypes.GIF, "", props());
      assertExtraction(TikaReachableTypes.BMP, "", props());
      assertExtraction(TikaReachableTypes.TIFF, "", props());
   }

   public void testJavaClass() throws Exception
   {
      assertExtraction(TikaReachableTypes.JAVA_CLASS,
                       "public synchronized class Sample {\n    private String greeting;\n    public void Sample();\n"
                          + "    public String hello(String);\n}\n\n",
                       props("title", "Sample"));
   }

   public void testMp3() throws Exception
   {
      assertExtraction(TikaReachableTypes.MP3,
                       "Mp3title song\nMp3artist Band\nMp3album Record\n2020\nRock\n0.20897959\n",
                       props("creator", "Mp3artist Band", "title", "Mp3title song"));
   }

   public void testMidi() throws Exception
   {
      assertExtraction(TikaReachableTypes.MIDI, "Miditrack melodyMiditext remark\n", props());
   }

   public void testAudio() throws Exception
   {
      assertExtraction(TikaReachableTypes.WAV, "", props());
      assertExtraction(TikaReachableTypes.AU, "", props());
      assertExtraction(TikaReachableTypes.AIFF, "", props());
   }

   public void testRtf() throws Exception
   {
      // Without the RTF parser the plain-text parser serves the type (RTF is a text/plain subtype)
      // and returns the control words along with the text.
      for (TikaReachableTypes type : new TikaReachableTypes[]{TikaReachableTypes.RTF, TikaReachableTypes.TEXT_RTF})
      {
         assertTextContains(type, "Rtfsample paragraph alpha");
         try (InputStream is = type.openStream())
         {
            String text = service.getDocumentReader(type.getMimeType()).getContentAsText(is);
            assertFalse(type.getMimeType() + " text holds RTF control words: " + text, text.contains("\\rtf1"));
         }
      }
   }

   public void testCsv() throws Exception
   {
      assertTextContains(TikaReachableTypes.CSV, "Csvalpha");
   }

   public void testTsv() throws Exception
   {
      assertTextContains(TikaReachableTypes.TSV, "Tsvalpha");
   }

   private void assertTextContains(TikaReachableTypes type, String word) throws Exception
   {
      String mimeType = type.getMimeType();
      DocumentReader reader = service.getDocumentReader(mimeType);
      assertTrue(mimeType + " is expected to be served by Tika", reader instanceof TikaDocumentReader);
      try (InputStream is = type.openStream())
      {
         String text = reader.getContentAsText(is);
         assertTrue(mimeType + " text '" + text + "' holds '" + word + "'", text.contains(word));
      }
      try (InputStream is = type.openStream())
      {
         String text = read(((AdvancedDocumentReader)reader).getContentAsReader(is));
         assertTrue(mimeType + " text as a reader '" + text + "' holds '" + word + "'", text.contains(word));
      }
   }

   private void assertExtraction(TikaReachableTypes type, String expectedText, Map<String, String> expectedProps)
      throws Exception
   {
      String mimeType = type.getMimeType();
      DocumentReader reader = service.getDocumentReader(mimeType);
      assertTrue(mimeType + " is expected to be served by Tika", reader instanceof TikaDocumentReader);

      try (InputStream is = type.openStream())
      {
         assertEquals(mimeType + " text", expectedText, reader.getContentAsText(is));
      }
      try (InputStream is = type.openStream())
      {
         assertEquals(mimeType + " text as a reader", expectedText, read(((AdvancedDocumentReader)reader).getContentAsReader(is)));
      }
      try (InputStream is = type.openStream())
      {
         assertEquals(mimeType + " properties", expectedProps, toMap(reader.getProperties(is)));
      }
   }

   private String read(Reader reader) throws Exception
   {
      try (Reader r = reader)
      {
         StringBuilder text = new StringBuilder();
         int c;
         while ((c = r.read()) != -1)
         {
            text.append((char)c);
         }
         return text.toString();
      }
   }

   private Map<String, String> props(String... namesAndValues)
   {
      Map<String, String> props = new HashMap<>();
      for (int i = 0; i < namesAndValues.length; i += 2)
      {
         props.put(namesAndValues[i], namesAndValues[i + 1]);
      }
      return props;
   }

   private Map<String, String> toMap(Properties properties)
   {
      Map<String, String> props = new HashMap<>();
      for (Map.Entry<Object, Object> entry : properties.entrySet())
      {
         Object value = entry.getValue();
         props.put(((QName)entry.getKey()).getName(),
                   value instanceof Date date ? date.toInstant().toString() : String.valueOf(value));
      }
      return props;
   }
}
