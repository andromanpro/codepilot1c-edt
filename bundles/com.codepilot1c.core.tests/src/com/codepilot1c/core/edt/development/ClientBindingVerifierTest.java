package com.codepilot1c.core.edt.development;
import org.junit.Test;import static org.junit.Assert.*;import java.util.*;
public class ClientBindingVerifierTest {
 @Test public void quotedAndUnquotedConnectionsReserveTheSameBase() {
  assertEquals(ClientBindingVerifier.targetHash("File=\"C:/fixture/base\";Usr=\"one\";Pwd=\"secret\";"),
          ClientBindingVerifier.targetHash(" File = C:/fixture/base ;Usr=two;Pwd=another; "));
  assertEquals(ClientBindingVerifier.targetHash("Srvr=\"LOCALHOST\";Ref=\"Test\";"),
          ClientBindingVerifier.targetHash("Srvr=localhost;Ref=test;Pwd=\"embedded;File=fake;\";"));
 }
 @Test public void malformedAndDuplicateConnectionTargetsAreRejected() {
  for (String value : List.of("File=C:/one;File=\"C:/two\";", "File=C:/one;Srvr=host;Ref=base;",
          "File=C:/one;broken", "File=\"C:/one\"junk;", "File=;", "Pwd=\";File=fake;\";")) {
   assertThrows(value, IllegalArgumentException.class, () -> ClientBindingVerifier.targetHash(value));
  }
 }
 @Test public void nativeStandaloneConnectionMatchesTheWebClientArgument() {
  String expected = ClientBindingVerifier.targetHash("ws=\"http://LOCALHOST:8334/Case\";");
  assertEquals(expected, ClientBindingVerifier.processTarget(List.of("ENTERPRISE", "/WShttp://localhost:8334/Case")));
  assertEquals(expected, ClientBindingVerifier.processTarget(List.of("/WS", "http://localhost:8334/Case")));
  assertNotEquals(expected, ClientBindingVerifier.processTarget(List.of("/WShttp://localhost:8334/case")));
  assertNotEquals(expected, ClientBindingVerifier.processTarget(List.of("/WShttp://localhost:8335/Case")));
 }
 @Test public void mixedOrInvalidWebTargetsFailClosed() {
  for (String value : List.of("ws=http://localhost:8334/;File=C:/fixture;",
          "ws=http://localhost:8334/;WS=http://localhost:8334/;",
          "ws=ftp://localhost:8334/;", "ws=http://login@localhost:8334/;",
          "ws=http://localhost:8334/#fragment;", "ws=http://localhost:8334/?target=other;")) {
   assertThrows(value, IllegalArgumentException.class, () -> ClientBindingVerifier.targetHash(value));
  }
  assertThrows(IllegalArgumentException.class,
          () -> ClientBindingVerifier.processTarget(List.of("/Fbase", "/WShttp://localhost:8334/")));
 }
 static final String CONN="File=\"C:/fixture/base\";",HASH=ClientBindingVerifier.targetHash(CONN);
 static class Backend implements ClientBindingVerifier.Backend {
  String connection=CONN,processHash=HASH,name="Client",executable="1cv8c.exe";long pid=42;boolean connected=true,drift;int reads;
  public Map<String,Object> state(){return Map.of("testClientConnected",connected,"testClientProfile",name);}
  public String profiles(){return "## Профиль: "+name+"\n| Свойство | Значение |\n|----------|----------|\n| Строка подключения | "+connection+" |\n| PID | "+pid+" |\n| Статус | ✅ подключён |\n| Дополнительные параметры | /Psecret |\n";}
  public Map<String,Object> process(long id){return Map.of("name",executable,"started_at",drift&&reads++>0?"2026-11-09T00:00:01Z":"2026-11-09T00:00:00Z","base_identity_sha256",processHash);}
 }
 @Test public void requiresActualProcessAndReturnsNoCredentials(){var r=ClientBindingVerifier.verify(HASH,new Backend());assertEquals(true,r.get("live_client_binding_verified"));assertEquals(42L,r.get("process_id"));assertFalse(r.toString().contains("secret"));assertFalse(r.toString().contains("C:/fixture"));}
 @Test public void profileMatchCannotHideOtherLiveBase(){var b=new Backend();b.processHash="other";assertEquals("live_process_targets_another_base",ClientBindingVerifier.verify(HASH,b).get("reason"));}
 @Test public void profileMismatchFailsBeforeProcess(){var b=new Backend();b.connection="File=\"C:/other\";";assertEquals("profile_targets_another_base",ClientBindingVerifier.verify(HASH,b).get("reason"));}
 @Test public void restartedPidIsNotSameClient(){var b=new Backend();b.drift=true;assertEquals(false,ClientBindingVerifier.verify(HASH,b).get("live_client_binding_verified"));}
 @Test public void disconnectedAndMissingPidAreNotVerified(){var b=new Backend();b.connected=false;assertEquals(false,ClientBindingVerifier.verify(HASH,b).get("live_client_binding_verified"));b.connected=true;b.pid=0;assertEquals(false,ClientBindingVerifier.verify(HASH,b).get("live_client_binding_verified"));}
 @Test public void onlyOneCClientExecutablesAreAccepted(){var b=new Backend();b.executable="1cedt.exe";assertEquals(false,ClientBindingVerifier.verify(HASH,b).get("live_client_binding_verified"));}
 @Test public void duplicateProfilesNeverGuess(){var b=new Backend(){public String profiles(){return super.profiles()+super.profiles();}};assertEquals(false,ClientBindingVerifier.verify(HASH,b).get("live_client_binding_verified"));}
 @Test public void processTargetSupportsExplicitFileAndServer(){assertEquals(HASH,ClientBindingVerifier.processTarget(List.of("ENTERPRISE","/F","C:/fixture/base","/Nadmin")));assertEquals(HASH,ClientBindingVerifier.processTarget(List.of("/FC:/fixture/base")));assertEquals(ClientBindingVerifier.targetHash("Srvr=\"LOCALHOST\";Ref=\"Test\";Usr=\"admin\";Pwd=\"secret\";"),ClientBindingVerifier.processTarget(List.of("/Slocalhost\\test")));}
 @Test public void ambiguousOrImplicitProcessTargetsFailClosed(){assertThrows(IllegalArgumentException.class,()->ClientBindingVerifier.processTarget(List.of("/Fone","/Ftwo")));assertThrows(IllegalArgumentException.class,()->ClientBindingVerifier.processTarget(List.of("/IBNamealias")));assertThrows(IllegalArgumentException.class,()->ClientBindingVerifier.targetHash("File=\"C:/a\";File=\"C:/b\";"));}
 @Test public void missingProcessArgumentsReturnsUnverified(){var b=new Backend(){public Map<String,Object> process(long id){throw new IllegalStateException("inaccessible");}};assertEquals(false,ClientBindingVerifier.verify(HASH,b).get("live_client_binding_verified"));}
 @org.junit.Test public void nativeWindowsProcessArgumentsCarryRealIdentity()throws Exception{org.junit.Assume.assumeTrue(System.getProperty("os.name","").toLowerCase().contains("windows"));var p=ProcessHandle.current();assertFalse(ClientBindingVerifier.windowsArguments(p.pid(),p.info().command().orElseThrow(),p.info().startInstant().orElseThrow()).isEmpty());}
 @org.junit.Test public void groupedVanessaPidIsAccepted(){var b=new Backend(){public String profiles(){return super.profiles().replace("| PID | 42 |","| PID | 000 042 |");}};assertEquals(true,ClientBindingVerifier.verify(HASH,b).get("live_client_binding_verified"));}
 @org.junit.Test public void missingOptionalNativeBackendFailsClosed(){var b=new Backend(){public Map<String,Object> process(long pid){throw new NoClassDefFoundError("missing native backend");}};assertEquals(false,ClientBindingVerifier.verify(HASH,b).get("live_client_binding_verified"));}
 @Test public void sameProfileSwitchingToAnotherLivePidIsRejected(){var b=new Backend(){int profiles;public String profiles(){if(profiles++>0)pid=43;return super.profiles();}};assertEquals("active_profile_changed_during_verification",ClientBindingVerifier.verify(HASH,b).get("reason"));}
 @Test public void sameProfileChangingConnectionDuringVerificationIsRejected(){var b=new Backend(){int profiles;public String profiles(){if(profiles++>0)connection="File=\"C:/other\";";return super.profiles();}};assertEquals("active_profile_changed_during_verification",ClientBindingVerifier.verify(HASH,b).get("reason"));}
}
