// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.lang.reflect.Proxy;
import java.util.function.Function;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;

import com._1c.g5.v8.dt.mcore.Picture;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.model.PlatformFactory;

public class StandardPicturesTest {
    @Test
    public void keepsTheProxyProvidedByTheVersionedCatalogue() {
        Picture standard = picture("v8:/Pictures/Std/v8.3.27#/Open");
        Picture extended = picture("v8:/Pictures/StdExt/v8.3.27#/Open");
        var provider = provider(address -> switch (address) {
            case "StdPicture.Open" -> standard;
            case "StdExtPicture.Open" -> extended;
            default -> null;
        });
        assertSame(standard, StandardPictures.resolve("StdPicture.Open", provider));
        assertSame(extended, StandardPictures.resolve("StdExtPicture.Open", provider));
        assertEquals("StdPicture.Open", StandardPictures.describe(standard));
        assertEquals("StdExtPicture.Open", StandardPictures.describe(extended));
    }

    @Test
    public void rejectsUnknownNamesAndInvalidCatalogueReplies() {
        var absent = assertThrows(MetadataOperationException.class, () ->
                StandardPictures.resolve("StdPicture.Absent", provider(address -> {
                    throw new IllegalArgumentException(address);
                })));
        assertEquals(MetadataOperationCode.INVALID_PROPERTY_VALUE, absent.getCode());

        var unrelated = assertThrows(MetadataOperationException.class, () ->
                StandardPictures.resolve("StdPicture.Absent", provider(address ->
                        picture("platform:/resource/Fixture/Source#/Open"))));
        assertEquals(MetadataOperationCode.INVALID_PROPERTY_VALUE, unrelated.getCode());
    }

    private static Picture picture(String uri) {
        var picture = PlatformFactory.eINSTANCE.createPlatformPicture();
        ((InternalEObject) picture).eSetProxyURI(URI.createURI(uri));
        return picture;
    }

    private static IEObjectProvider provider(Function<String, Picture> pictures) {
        return (IEObjectProvider) Proxy.newProxyInstance(IEObjectProvider.class.getClassLoader(),
                new Class<?>[] {IEObjectProvider.class}, (proxy, method, arguments) -> {
                    assertEquals("createProxy", method.getName());
                    return pictures.apply((String) arguments[0]);
                });
    }
}
