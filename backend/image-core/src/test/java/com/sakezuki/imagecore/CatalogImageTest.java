package com.sakezuki.imagecore;

import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class CatalogImageTest {
    @Test void standardCanvasKeepsSmallTransparentRasterAtNativeScale() throws Exception {
        var input=new BufferedImage(200,400,BufferedImage.TYPE_INT_ARGB);
        var graphics=input.createGraphics();
        graphics.setColor(Color.BLUE);
        graphics.fillRect(50,25,100,350);
        graphics.dispose();
        var result=ImageTransform.convertCatalog(ImageTransform.PNG,encode(input,"png"),new ImageTransform.Edit(0,null));
        assertEquals("image-v3",result.version());
        assertEquals("image/jpeg",result.transformed().mimeType());
        assertEquals(800,result.transformed().width());
        assertEquals(1200,result.transformed().height());
        var decoded=ImageIO.read(new ByteArrayInputStream(result.bytes()));
        assertEquals(0xffffff,decoded.getRGB(300,600)&0xffffff);
        assertEquals(0xffffff,decoded.getRGB(600,600)&0xffffff);
        assertTrue((decoded.getRGB(400,600)&255)>200);
        assertTrue(result.bytes().length<=ImageTransform.CATALOG_MAX_BYTES);
    }

    @Test void exifAndUserRotationAreAppliedBeforeCropAndMetadataIsDiscarded() throws Exception {
        var input=new BufferedImage(320,200,BufferedImage.TYPE_INT_RGB);
        var bytes=encode(input,"jpg");
        byte[] exif=ByteBuffer.allocate(36).putShort((short)0xffe1).putShort((short)34)
                .put(new byte[]{'E','x','i','f',0,0,'M','M',0,42}).putInt(8).putShort((short)1)
                .putShort((short)0x112).putShort((short)3).putInt(1).putShort((short)6).putShort((short)0)
                .putInt(0).array();
        // 첫 IFD의 방향 항목만 있는 최소 APP1을 만든다.
        var withMetadata=new ByteArrayOutputStream();
        withMetadata.write(bytes,0,2);
        withMetadata.write(exif);
        withMetadata.write(bytes,2,bytes.length-2);
        byte[] oriented=withMetadata.toByteArray();
        assertEquals(6,ExifOrientation.read(ImageTransform.JPEG,oriented));
        var result=ImageTransform.convertCatalog(ImageTransform.JPEG,oriented,
                new ImageTransform.Edit(0,new ImageTransform.Crop(20,250,100,60)));
        assertEquals(1,ExifOrientation.read(ImageTransform.JPEG,result.bytes()));
        assertFalse(new String(result.bytes(),java.nio.charset.StandardCharsets.ISO_8859_1).contains("Exif"));
        assertThrows(ImageFailure.class,() -> ImageTransform.convertCatalog(ImageTransform.JPEG,oriented,
                new ImageTransform.Edit(90,new ImageTransform.Crop(20,250,100,60))));
        assertThrows(ImageFailure.class,() -> ImageTransform.convertCatalog(ImageTransform.JPEG,
                new byte[ImageTransform.CATALOG_INPUT_BYTES+1],new ImageTransform.Edit(0,null)));
    }

    @Test void representativeLabelFixture() throws Exception {
        var image=new BufferedImage(1200,1800,BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();
        g.setPaint(new java.awt.GradientPaint(0,0,new Color(237,230,217),1200,1800,new Color(160,146,127)));
        g.fillRect(0,0,1200,1800);
        g.setColor(new Color(33,58,30));
        g.fillRoundRect(378,480,444,1150,150,150);
        g.fillRoundRect(510,200,180,550,65,65);
        g.setColor(new Color(163,131,74));
        g.fillRoundRect(505,170,190,125,26,26);
        g.setColor(new Color(250,244,216));
        g.fillRect(398,785,404,570);
        g.setColor(new Color(88,27,25));
        g.setFont(new java.awt.Font("Serif",java.awt.Font.BOLD,72));
        g.drawString("SAKE",483,945);
        g.setFont(new java.awt.Font("Serif",java.awt.Font.PLAIN,30));
        g.drawString("SYNTHETIC LABEL",456,1110);
        g.drawString("720 mL / 15% vol",465,1170);
        g.dispose();
        var input=encode(image,"png");
        var heap=java.lang.management.ManagementFactory.getMemoryMXBean();
        long before=heap.getHeapMemoryUsage().getUsed();
        long start=System.nanoTime();
        var result=ImageTransform.convertCatalog(ImageTransform.PNG,input,
                new ImageTransform.Edit(0,new ImageTransform.Crop(100,70,1000,1650)));
        double millis=(System.nanoTime()-start)/1_000_000.0;
        long after=heap.getHeapMemoryUsage().getUsed();
        assertTrue(result.bytes().length>0 && result.bytes().length<=ImageTransform.CATALOG_MAX_BYTES);
        var output=System.getenv("UGC_REVIEW_SAMPLE");
        if (output!=null) {
            Files.write(Path.of(output),result.bytes());
            System.out.printf("synthetic input=%d output=%d dimensions=800x1200 elapsed_ms=%.1f heap_before=%d heap_after=%d%n",
                    input.length,result.bytes().length,millis,before,after);
        }
    }

    private static byte[] encode(BufferedImage image,String format) throws Exception {
        var bytes=new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image,format,bytes));
        return bytes.toByteArray();
    }
}
