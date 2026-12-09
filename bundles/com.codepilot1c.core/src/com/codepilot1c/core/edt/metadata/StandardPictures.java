// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.metadata;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.Picture;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;

/** Symbolic addresses from the selected EDT platform's standard picture catalogue. */
public final class StandardPictures {
    private static final String STANDARD = "StdPicture.";
    private static final String EXTENDED = "StdExtPicture.";

    private StandardPictures() { }

    static boolean isAddress(String address) {
        return address.startsWith(STANDARD) || address.startsWith(EXTENDED);
    }

    static Picture resolve(String address, String platformVersion) {
        if (platformVersion == null) {
            throw unavailable(null);
        }
        IEObjectProvider provider;
        try {
            provider = IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.PICTURE,
                    Version.create(platformVersion));
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
        if (provider == null) {
            throw unavailable(null);
        }
        return resolve(address, provider);
    }

    static Picture resolve(String address, IEObjectProvider provider) {
        try {
            // A provider-created reference retains the versioned platform URI used by BM export.
            if (provider.createProxy(address) instanceof Picture picture && describe(picture) != null) {
                return picture;
            }
        } catch (IllegalArgumentException e) {
            throw unknown(address, e);
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
        throw unknown(address, null);
    }

    public static String describe(Picture picture) {
        if (picture == null) {
            return null;
        }
        var uri = EcoreUtil.getURI(picture);
        String fragment = uri.fragment();
        if (!"v8".equals(uri.scheme()) || uri.segmentCount() != 3 || !"Pictures".equals(uri.segment(0))
                || fragment == null || !fragment.startsWith("/") || fragment.length() == 1) {
            return null;
        }
        return switch (uri.segment(1)) {
            case "Std" -> STANDARD + fragment.substring(1);
            case "StdExt" -> EXTENDED + fragment.substring(1);
            default -> null;
        };
    }

    private static MetadataOperationException unknown(String address, Throwable cause) {
        return new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE,
                "Unknown platform picture: " + address, false, cause);
    }

    private static MetadataOperationException unavailable(Throwable cause) {
        return new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                "EDT platform picture catalogue is unavailable for the project version", false, cause);
    }
}
