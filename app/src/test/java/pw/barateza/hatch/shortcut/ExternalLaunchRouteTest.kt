package pw.barateza.hatch.shortcut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pw.barateza.hatch.model.ExternalMatchUrl
import pw.barateza.hatch.model.TunnelConfig
import pw.barateza.hatch.model.TunnelProfile

class ExternalLaunchRouteTest {

  @Test
  fun parsesCanonicalHashUrlAppLinkPreservingFullRelativePathQueryAndInnerFragment() {
    val uri =
      "https://incorzz.github.io/hatch/open/?lk_mobile_jump_to_browser=true" +
        "#url=https%3A%2F%2Fapp.example.com%2Fapp-a%2Fsessions%2F42%3Ftab%3Dlogs%26q%3Dc%2B%2B%23bottom"
    val result = ExternalLaunchRoute.parse(ExternalLaunchRoute.ACTION_VIEW, uri)

    assertEquals(
      ExternalLaunchParseResult.Valid(
        ExternalLaunchTarget(
          rawUrl = "https://app.example.com/app-a/sessions/42?tab=logs&q=c++#bottom",
          scheme = "https",
          host = "app.example.com",
          explicitPort = null,
          effectivePort = 443,
          targetPath = "/app-a/sessions/42?tab=logs&q=c++#bottom",
        ),
      ),
      result,
    )
  }

  @Test
  fun parsesUnencodedHashAndDirectHashAndLocalQueryFallbackForms() {
    val cases =
      listOf(
        "https://incorzz.github.io/hatch/open/?lk_mobile_jump_to_browser=true#url=https://app.example.com/tasks/9?a=1&b=2#top",
        "https://incorzz.github.io/hatch/open/#https://app.example.com/tasks/9?a=1&b=2#top",
        "https://incorzz.github.io/hatch/#https%3A%2F%2Fapp.example.com%2Ftasks%2F9%3Fa%3D1%26b%3D2%23top",
        "https://incorzz.github.io/hatch?url=https%3A%2F%2Fapp.example.com%2Ftasks%2F9%3Fa%3D1%26b%3D2%23top",
        "hatch://open?url=https%3A%2F%2Fapp.example.com%2Ftasks%2F9%3Fa%3D1%26b%3D2%23top",
        "hatch://open/#url=https%3A%2F%2Fapp.example.com%2Ftasks%2F9%3Fa%3D1%26b%3D2%23top",
      )
    val expected =
      ExternalLaunchParseResult.Valid(
        ExternalLaunchTarget(
          rawUrl = "https://app.example.com/tasks/9?a=1&b=2#top",
          scheme = "https",
          host = "app.example.com",
          explicitPort = null,
          effectivePort = 443,
          targetPath = "/tasks/9?a=1&b=2#top",
        ),
      )
    for (url in cases) {
      assertEquals(url, expected, ExternalLaunchRoute.parse(ExternalLaunchRoute.ACTION_VIEW, url))
    }
  }

  @Test
  fun parsesExplicitPortAndIpv6TargetsAndDefaultsEmptyPathToSlash() {
    val withPort =
      ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "https://incorzz.github.io/hatch/open/#url=http%3A%2F%2Fdev.internal%3A3080",
      ) as ExternalLaunchParseResult.Valid
    assertEquals("http", withPort.target.scheme)
    assertEquals("dev.internal", withPort.target.host)
    assertEquals(3080, withPort.target.explicitPort)
    assertEquals(3080, withPort.target.effectivePort)
    assertEquals("/", withPort.target.targetPath)
    assertEquals("dev.internal:3080", withPort.target.displayEndpoint)

    val ipv6 =
      ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "https://incorzz.github.io/hatch/open/#url=https%3A%2F%2F%5B2001%3Adb8%3A%3A1%5D%3A8443%2Fjobs%2F7",
      ) as ExternalLaunchParseResult.Valid
    assertEquals("2001:db8::1", ipv6.target.host)
    assertEquals(8443, ipv6.target.explicitPort)
    assertEquals("/jobs/7", ipv6.target.targetPath)
    assertEquals("[2001:db8::1]:8443", ipv6.target.displayEndpoint)
  }

  @Test
  fun doesNotAcceptLegacyProfileParameterWithoutTargetUrl() {
    assertEquals(
      ExternalLaunchParseResult.MissingTargetUrl,
      ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "https://incorzz.github.io/hatch/open/?profile=prof-123&path=%2Ftasks%2F1",
      ),
    )
    assertEquals(
      ExternalLaunchParseResult.MissingTargetUrl,
      ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "hatch://open?profile=prof-123&path=%2Ftasks%2F1",
      ),
    )
  }

  @Test
  fun rejectsUnsupportedOuterEnvelopesAndMalformedTargetUrls() {
    val badOuter =
      listOf(
        ShortcutRoute.ACTION_OPEN_SHORTCUT to "https://incorzz.github.io/hatch/open/#url=https://a.com/",
        null to "https://incorzz.github.io/hatch/open/#url=https://a.com/",
        ExternalLaunchRoute.ACTION_VIEW to null,
        ExternalLaunchRoute.ACTION_VIEW to "http://incorzz.github.io/hatch/open/#url=https://a.com/",
        ExternalLaunchRoute.ACTION_VIEW to "https://evil.example.com/hatch/open/#url=https://a.com/",
        ExternalLaunchRoute.ACTION_VIEW to "https://user@incorzz.github.io/hatch/open/#url=https://a.com/",
        ExternalLaunchRoute.ACTION_VIEW to "https://incorzz.github.io:8443/hatch/open/#url=https://a.com/",
        ExternalLaunchRoute.ACTION_VIEW to "https://incorzz.github.io/hatch/evil#url=https://a.com/",
        ExternalLaunchRoute.ACTION_VIEW to "hatch://profile/abc",
        ExternalLaunchRoute.ACTION_VIEW to "hatch://open/extra?url=https://a.com/",
      )
    for ((action, uri) in badOuter) {
      assertEquals(
        "Expected UnsupportedActionOrUri for ($action, $uri)",
        ExternalLaunchParseResult.UnsupportedActionOrUri,
        ExternalLaunchRoute.parse(action, uri),
      )
    }

    val badTargets =
      listOf(
        "https://incorzz.github.io/hatch/open/#url=javascript%3Aalert(1)",
        "https://incorzz.github.io/hatch/open/#url=file%3A%2F%2F%2Fetc%2Fhosts",
        "https://incorzz.github.io/hatch/open/#url=https%3A%2F%2Fuser%40app.example.com%2Ftasks",
        "https://incorzz.github.io/hatch/open/#url=https%3A%2F%2Fapp.example.com%2Fauth%2Flogin",
        "https://incorzz.github.io/hatch/open/#url=https%3A%2F%2Fapp.example.com%2Fauth%2Flogged-out",
        "https://incorzz.github.io/hatch/open/#url=https%3A%2F%2Fapp.example.com%2Ffoo%5Cbar",
        "https://incorzz.github.io/hatch/open/#url=%ZZ",
        "https://incorzz.github.io/hatch/open/#url=not-a-full-url",
      )
    for (uri in badTargets) {
      val result = ExternalLaunchRoute.parse(ExternalLaunchRoute.ACTION_VIEW, uri)
      assertTrue("Expected InvalidTargetUrl for $uri, got $result", result is ExternalLaunchParseResult.InvalidTargetUrl)
    }
  }

  @Test
  fun externalMatchUrlNormalizesValidRulesAndRejectsMalformedOnes() {
    assertEquals("", ExternalMatchUrl.normalizeOrNull("   "))
    assertEquals("app.example.com", ExternalMatchUrl.normalizeOrNull("APP.EXAMPLE.COM"))
    assertEquals("app.example.com:3080", ExternalMatchUrl.normalizeOrNull("app.example.com:3080/"))
    assertEquals(
      "https://corp.internal/app-a",
      ExternalMatchUrl.normalizeOrNull("HTTPS://Corp.Internal/app-a/"),
    )
    assertEquals(
      "http://[2001:db8::1]:8080/ui",
      ExternalMatchUrl.normalizeOrNull("http://[2001:DB8::1]:8080/ui/"),
    )

    assertNull(ExternalMatchUrl.normalizeOrNull("ftp://app.example.com"))
    assertNull(ExternalMatchUrl.normalizeOrNull("https://user@app.example.com"))
    assertNull(ExternalMatchUrl.normalizeOrNull("https://app.example.com?a=1"))
    assertNull(ExternalMatchUrl.normalizeOrNull("https://app.example.com#sec"))
    assertNull(ExternalMatchUrl.normalizeOrNull("https://app.example.com/auth/login"))
    assertNull(ExternalMatchUrl.normalizeOrNull("app.example.com:99999"))
    assertNull(ExternalMatchUrl.normalizeOrNull("has space.example.com"))

    assertTrue(ExternalMatchUrl.matchesPathPrefix("/app/tasks/1", "/app"))
    assertTrue(ExternalMatchUrl.matchesPathPrefix("/app?x=1", "/app"))
    assertFalse(ExternalMatchUrl.matchesPathPrefix("/apple/1", "/app"))
  }

  @Test
  fun resolvesProfilesByExplicitMatchUrlPriorityPortAndLongestPathPrefix() {
    val rootProfile =
      TunnelProfile(
        id = "p-root",
        name = "Root",
        config = TunnelConfig(host = "10.0.0.1", remotePort = 3080),
        externalMatchUrl = "https://corp.internal",
      )
    val appAProfile =
      TunnelProfile(
        id = "p-app-a",
        name = "App A",
        config = TunnelConfig(host = "10.0.0.1", remotePort = 3081),
        externalMatchUrl = "https://corp.internal/app-a",
      )
    val port8443Profile =
      TunnelProfile(
        id = "p-8443",
        name = "App 8443",
        config = TunnelConfig(host = "10.0.0.1", remotePort = 8443),
        externalMatchUrl = "corp.internal:8443",
      )
    val fallbackSameHost =
      TunnelProfile(
        id = "p-fallback",
        name = "Fallback",
        config = TunnelConfig(host = "corp.internal", remotePort = 3080),
        externalMatchUrl = "",
      )

    val profiles = listOf(rootProfile, appAProfile, port8443Profile, fallbackSameHost)

    // Longest path prefix wins and full path `/app-a/tasks/1` is preserved intact.
    val tAppA =
      (ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "https://incorzz.github.io/hatch/open/#url=https%3A%2F%2Fcorp.internal%2Fapp-a%2Ftasks%2F1",
      ) as ExternalLaunchParseResult.Valid).target
    assertEquals(ProfileResolution.Found(appAProfile), ExternalLaunchRoute.resolveProfile(profiles, tAppA))
    assertEquals("/app-a/tasks/1", tAppA.targetPath)

    // Boundary check: `/app-ab` must NOT match `/app-a`, so it falls through to rootProfile.
    val tAppAb =
      (ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "https://incorzz.github.io/hatch/open/#url=https%3A%2F%2Fcorp.internal%2Fapp-ab",
      ) as ExternalLaunchParseResult.Valid).target
    assertEquals(ProfileResolution.Found(rootProfile), ExternalLaunchRoute.resolveProfile(profiles, tAppAb))

    // Explicit port 8443 beats wildcard port rule on the same host.
    val t8443 =
      (ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "https://incorzz.github.io/hatch/open/#url=https%3A%2F%2Fcorp.internal%3A8443%2Fstatus",
      ) as ExternalLaunchParseResult.Valid).target
    assertEquals(ProfileResolution.Found(port8443Profile), ExternalLaunchRoute.resolveProfile(profiles, t8443))
  }

  @Test
  fun resolvesProfilesAutomaticallyBySshHostRemotePortAndStartPathWhenNoExplicitMatchUrl() {
    val svc3080 =
      TunnelProfile(
        id = "p-3080",
        name = "Main",
        config = TunnelConfig(host = "vps.example.com", remotePort = 3080),
        startPath = "/",
      )
    val svc8080 =
      TunnelProfile(
        id = "p-8080",
        name = "Admin",
        config = TunnelConfig(host = "vps.example.com", remotePort = 8080),
        startPath = "/admin",
      )
    val profiles = listOf(svc3080, svc8080)

    // Explicit port :8080 matches remotePort == 8080 uniquely.
    val t8080 =
      (ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "https://incorzz.github.io/hatch/open/#url=http%3A%2F%2Fvps.example.com%3A8080%2Fadmin%2Fusers",
      ) as ExternalLaunchParseResult.Valid).target
    assertEquals(ProfileResolution.Found(svc8080), ExternalLaunchRoute.resolveProfile(profiles, t8080))

    // Unmatched explicit port :9999 fails closed (never opens port 3080 or 8080 by mistake).
    val t9999 =
      (ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "https://incorzz.github.io/hatch/open/#url=http%3A%2F%2Fvps.example.com%3A9999%2F",
      ) as ExternalLaunchParseResult.Valid).target
    assertEquals(ProfileResolution.NotFound(t9999), ExternalLaunchRoute.resolveProfile(profiles, t9999))

    // Without port: `/admin/users` disambiguates via startPath longest prefix `/admin` > `/`.
    val tAdminPath =
      (ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "https://incorzz.github.io/hatch/open/#url=https%3A%2F%2Fvps.example.com%2Fadmin%2Fusers",
      ) as ExternalLaunchParseResult.Valid).target
    assertEquals(ProfileResolution.Found(svc8080), ExternalLaunchRoute.resolveProfile(profiles, tAdminPath))

    // Without port: `/tasks/1` matches only svc3080 (`startPath = /`), not svc8080 (`startPath = /admin`).
    val tTasks =
      (ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "https://incorzz.github.io/hatch/open/#url=https%3A%2F%2Fvps.example.com%2Ftasks%2F1",
      ) as ExternalLaunchParseResult.Valid).target
    assertEquals(ProfileResolution.Found(svc3080), ExternalLaunchRoute.resolveProfile(profiles, tTasks))

    // Tied candidates with identical host and root startPath fail closed as Ambiguous.
    val dupA = TunnelProfile(id = "a", config = TunnelConfig(host = "dup.example.com", remotePort = 3080))
    val dupB = TunnelProfile(id = "b", config = TunnelConfig(host = "dup.example.com", remotePort = 8080))
    val tDup =
      (ExternalLaunchRoute.parse(
        ExternalLaunchRoute.ACTION_VIEW,
        "https://incorzz.github.io/hatch/open/#url=https%3A%2F%2Fdup.example.com%2Ftasks%2F1",
      ) as ExternalLaunchParseResult.Valid).target
    assertEquals(ProfileResolution.Ambiguous(tDup, 2), ExternalLaunchRoute.resolveProfile(listOf(dupA, dupB), tDup))
  }

  @Test
  fun buildAppLinkUrlAndExampleTargetUrlRoundTripCleanly() {
    val profile =
      TunnelProfile(
        id = "p-1",
        config = TunnelConfig(host = "10.0.0.5", remotePort = 3080),
        startPath = "/dashboard",
        externalMatchUrl = "https://harness.internal/app",
      )
    val exampleTarget = ExternalLaunchRoute.buildExampleTargetUrl(profile)
    assertNotNull(exampleTarget)
    assertEquals("https://harness.internal/app", exampleTarget)

    val appLink = ExternalLaunchRoute.buildAppLinkUrl("$exampleTarget/runs/42?view=diff#L10")
    assertEquals(
      "https://incorzz.github.io/hatch/open/?lk_mobile_jump_to_browser=true#url=https%3A%2F%2Fharness.internal%2Fapp%2Fruns%2F42%3Fview%3Ddiff%23L10",
      appLink,
    )

    val parsed = ExternalLaunchRoute.parse(ExternalLaunchRoute.ACTION_VIEW, appLink) as ExternalLaunchParseResult.Valid
    assertEquals(ProfileResolution.Found(profile), ExternalLaunchRoute.resolveProfile(listOf(profile), parsed.target))
    assertEquals("/app/runs/42?view=diff#L10", parsed.target.targetPath)
  }
}
