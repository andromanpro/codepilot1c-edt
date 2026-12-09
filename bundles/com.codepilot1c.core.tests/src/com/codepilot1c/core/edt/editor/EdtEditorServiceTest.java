package com.codepilot1c.core.edt.editor;
import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;
public class EdtEditorServiceTest {
    @Test public void currentSourcesReadUnsavedTextAndLeaveTheEditorUntouched() {
        var document = new org.eclipse.jface.text.Document("saved text");
        document.set("unsaved content");
        var editor = textEditor("P", "/P/src/Module.bsl", document);
        Map<?,?> sources = (Map<?,?>) EdtEditorService.sourceSnapshots(List.of(editor), "P", "/P/src/Module.bsl").get("sources");
        Map<?,?> value = (Map<?,?>) sources.get("/P/src/Module.bsl");
        assertEquals("unsaved content", value.get("text"));
        assertEquals(true, value.get("dirty"));
        assertEquals(document.getModificationStamp(), value.get("modification_stamp"));
        assertEquals("unsaved content", document.get());
        assertTrue(((Map<?,?>) EdtEditorService.sourceSnapshots(List.of(editor), "Other", null).get("sources")).isEmpty());
    }

    @Test public void conflictingBuffersAreRejectedInsteadOfChoosingOneRevision() {
        var first = textEditor("P", "/P/src/Module.bsl", new org.eclipse.jface.text.Document("first"));
        var second = textEditor("P", "/P/src/Module.bsl", new org.eclipse.jface.text.Document("second"));
        assertThrows(IllegalStateException.class, () -> EdtEditorService.sourceSnapshots(List.of(first, second), "P", null));
    }

    private org.eclipse.ui.IEditorPart textEditor(String projectName, String path, org.eclipse.jface.text.IDocument document) {
        var project = (org.eclipse.core.resources.IProject) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{org.eclipse.core.resources.IProject.class}, (p,m,a) -> m.getName().equals("getName") ? projectName : null);
        var file = (org.eclipse.core.resources.IFile) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{org.eclipse.core.resources.IFile.class}, (p,m,a) -> switch (m.getName()) {
                    case "getProject" -> project;
                    case "getFullPath" -> new org.eclipse.core.runtime.Path(path);
                    default -> null;
                });
        var input = (org.eclipse.ui.IEditorInput) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{org.eclipse.ui.IEditorInput.class}, (p,m,a) -> m.getName().equals("getAdapter") ? file : null);
        var provider = (org.eclipse.ui.texteditor.IDocumentProvider) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{org.eclipse.ui.texteditor.IDocumentProvider.class}, (p,m,a) -> m.getName().equals("getDocument") ? document : null);
        return (org.eclipse.ui.IEditorPart) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{org.eclipse.ui.texteditor.ITextEditor.class}, (p,m,a) -> switch (m.getName()) {
                    case "getEditorInput" -> input;
                    case "getDocumentProvider" -> provider;
                    case "isDirty" -> true;
                    default -> throw new AssertionError("Unexpected editor action " + m.getName());
                });
    }

    @Test public void restoresOnlyMinimizedWindowsUnlessExplicitlyDisabled() {
        assertTrue(EdtEditorService.shouldRestoreWindow(true,Map.of()));
        assertTrue(EdtEditorService.shouldRestoreWindow(true,Map.of("auto_restore",true)));
        assertFalse(EdtEditorService.shouldRestoreWindow(false,Map.of()));
        assertFalse(EdtEditorService.shouldRestoreWindow(true,Map.of("auto_restore",false)));
    }
    @Test public void rejectsNonBooleanRestoreSetting() {
        for(Object value:List.of("false",0,1)) {
            assertThrows(IllegalArgumentException.class,()->EdtEditorService.shouldRestoreWindow(true,Map.of("auto_restore",value)));
        }
    }
    @Test public void normalizesObjectAndFormPaths() {
        assertEquals("Documents/Doc/Doc.mdo",EdtEditorService.normalizePath("src\\Documents\\Doc\\Doc.mdo"));
        assertEquals("Documents/Doc/Forms/Main/Form.form",EdtEditorService.normalizePath("Documents/Doc/Forms/Main/Form.form"));
    }
    @Test public void rejectsTraversalAbsoluteAndUnsupportedFiles() {
        for(String path:List.of("../Doc.mdo","Documents/../Doc.mdo","C:\\Doc.mdo","/Doc.mdo","//server/Doc.mdo","Documents//Doc.mdo","Documents/./Doc.mdo","Documents/Doc/Module.bsl","")) {
            assertThrows(path,IllegalArgumentException.class,()->EdtEditorService.normalizePath(path));
        }
    }
    private List<Map<String,Object>> tabs(){return List.of(Map.of("index",0,"id","main","title","Основные"),Map.of("index",1,"id","data","title","Данные 9"));}
    @Test public void selectsStableIdAndExactDisplayedTitleAndIndex() {
        assertEquals(1,EdtEditorService.selectTab(tabs(),Map.of("tab_id","data")));
        assertEquals(1,EdtEditorService.selectTab(tabs(),Map.of("tab_title","Данные 9")));
        assertEquals(0,EdtEditorService.selectTab(tabs(),Map.of("tab_index",0.0)));
    }
    @Test public void rejectsMissingAmbiguousAndInvalidSelection() {
        for(Map<String,Object> selection:List.<Map<String,Object>>of(Map.of(),Map.of("tab_id","main","tab_index",0),Map.of("tab_index",-1),Map.of("tab_index",0.5),Map.of("tab_title","Данные"),Map.of("tab_id","missing"))) {
            assertThrows(IllegalArgumentException.class,()->EdtEditorService.selectTab(tabs(),selection));
        }
        var duplicates=List.<Map<String,Object>>of(Map.of("index",0,"id","a","title","Same"),Map.of("index",1,"id","b","title","Same"));
        assertThrows(IllegalArgumentException.class,()->EdtEditorService.selectTab(duplicates,Map.of("tab_title","Same")));
    }
    @Test public void dirtyEditorNeverInvokesNativeClose() {
        int[] calls={0};
        var editor=(org.eclipse.ui.IEditorPart)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{org.eclipse.ui.IEditorPart.class},(p,m,a)->m.getName().equals("isDirty")?true:null);
        var page=(org.eclipse.ui.IWorkbenchPage)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{org.eclipse.ui.IWorkbenchPage.class},(p,m,a)->{calls[0]++;throw new AssertionError("Must not close dirty editor");});
        assertEquals("dirty_editor",EdtEditorService.closeCleanEditor(page,editor));assertEquals(0,calls[0]);
    }
    @Test public void cleanCloseMustBeConfirmedByRemainingReferences() {
        var editor=(org.eclipse.ui.IEditorPart)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{org.eclipse.ui.IEditorPart.class},(p,m,a)->m.getName().equals("isDirty")?false:null);
        var ref=(org.eclipse.ui.IEditorReference)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{org.eclipse.ui.IEditorReference.class},(p,m,a)->m.getName().equals("getEditor")?editor:null);
        for(boolean remains:List.of(false,true)) {
            var page=(org.eclipse.ui.IWorkbenchPage)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{org.eclipse.ui.IWorkbenchPage.class},(p,m,a)->{
                if(m.getName().equals("closeEditor")){assertSame(editor,a[0]);assertEquals(false,a[1]);return true;}
                if(m.getName().equals("getEditorReferences"))return remains?new org.eclipse.ui.IEditorReference[]{ref}:new org.eclipse.ui.IEditorReference[0];
                throw new AssertionError(m.getName());
            });
            assertEquals(remains?"close_refused":"closed",EdtEditorService.closeCleanEditor(page,editor));
        }
    }
    @Test public void failedOpenNeverClosesPreexistingOrDirtyEditors() {
        int[] calls={0};
        var dirty=(org.eclipse.ui.IEditorPart)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{org.eclipse.ui.IEditorPart.class},(p,m,a)->m.getName().equals("isDirty")?true:null);
        var page=(org.eclipse.ui.IWorkbenchPage)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{org.eclipse.ui.IWorkbenchPage.class},(p,m,a)->{calls[0]++;throw new AssertionError("Unsafe native call");});
        var existing=EdtEditorService.failedOpen(page,dirty,"editor@old",false,new Exception("bad tabs"));
        assertEquals("preexisting_retained",((Map<?,?>)existing.details().get("cleanup")).get("status"));
        var owned=EdtEditorService.failedOpen(page,dirty,"editor@new",true,new Exception("bad tabs"));
        assertEquals("dirty_editor",((Map<?,?>)owned.details().get("cleanup")).get("status"));assertEquals("editor@new",owned.details().get("editor_id"));assertEquals(0,calls[0]);
    }
}
