package pw.barateza.hatch.ui.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BusinessOriginPolicyTest {

  @Test
  fun parsesOnlyValidLoopbackBoundUrls() {
    val policy = BusinessOriginPolicy.fromBoundLocalUrl("http://127.0.0.1:18080")
    assertNotNull(policy)
    assertEquals("http://127.0.0.1:18080", policy!!.originUrl)
    assertEquals("http://127.0.0.1:18080/", policy.homeUrl)

    val customPath = BusinessOriginPolicy.fromBoundLocalUrl("http://127.0.0.1:18080", "/dashboard?tab=1")
    assertNotNull(customPath)
    assertEquals("http://127.0.0.1:18080/dashboard?tab=1", customPath!!.homeUrl)

    val sanitizedEscape = BusinessOriginPolicy.fromBoundLocalUrl("http://127.0.0.1:18080", "https://evil.example.com/")
    assertNotNull(sanitizedEscape)
    assertEquals("http://127.0.0.1:18080/", sanitizedEscape!!.homeUrl)

    assertNull(BusinessOriginPolicy.fromBoundLocalUrl("http://127.0.0.1:0"))
    assertNull(BusinessOriginPolicy.fromBoundLocalUrl("http://127.0.0.1:70000"))
    assertNull(BusinessOriginPolicy.fromBoundLocalUrl("https://example.com"))
    assertNull(BusinessOriginPolicy.fromBoundLocalUrl("http://localhost:3080"))
    assertNull(BusinessOriginPolicy.fromBoundLocalUrl("file:///etc/hosts"))
    assertNull(BusinessOriginPolicy.fromBoundLocalUrl("http://10.0.0.1:3080"))
  }

  @Test
  fun navigationAllowsOnlySameOriginAndInterceptsAuthPaths() {
    val policy = BusinessOriginPolicy("http", "127.0.0.1", 3080)

    assertEquals(
      NavigationDecision.ALLOW,
      policy.classifyNavigation("http", "127.0.0.1", 3080, "/dashboard"),
    )
    assertEquals(
      NavigationDecision.AUTH_REQUIRED,
      policy.classifyNavigation("http", "127.0.0.1", 3080, "/auth/login"),
    )
    assertEquals(
      NavigationDecision.AUTH_REQUIRED,
      policy.classifyNavigation("http", "127.0.0.1", 3080, "/auth/logged-out/"),
    )
    assertTrue(policy.isLoggedOutPath("/auth/logged-out"))
    assertTrue(policy.isLoggedOutPath("/auth/logged-out/"))
    assertFalse(policy.isLoggedOutPath("/auth/login"))

    // Wrong port, scheme, or host must be blocked.
    assertEquals(
      NavigationDecision.BLOCK,
      policy.classifyNavigation("http", "127.0.0.1", 3081, "/"),
    )
    assertEquals(
      NavigationDecision.BLOCK,
      policy.classifyNavigation("https", "127.0.0.1", 3080, "/"),
    )
    assertEquals(
      NavigationDecision.BLOCK,
      policy.classifyNavigation("https", "evil.example.com", 443, "/auth/login"),
    )
    assertEquals(
      NavigationDecision.BLOCK,
      policy.classifyNavigation("file", "", -1, "/data/local/tmp"),
    )
    assertEquals(
      NavigationDecision.BLOCK,
      policy.classifyNavigation("intent", "scan", -1, "/"),
    )
  }

  @Test
  fun subresourcesAllowSameOriginDataAndBlobOnly() {
    val policy = BusinessOriginPolicy("http", "127.0.0.1", 3080)

    assertTrue(policy.isAllowedSubresource("http", "127.0.0.1", 3080))
    assertTrue(policy.isAllowedSubresource("data", null, -1))
    assertTrue(policy.isAllowedSubresource("blob", "127.0.0.1", 3080))

    assertFalse(policy.isAllowedSubresource("http", "127.0.0.1", 3081))
    assertFalse(policy.isAllowedSubresource("https", "cdn.example.com", 443))
    assertFalse(policy.isAllowedSubresource("file", "", -1))
    assertFalse(policy.isAllowedSubresource("content", "com.android.providers", -1))
  }

  @Test
  fun resolveTargetUrlOrNullAcceptsOnlyValidSameOriginRelativePaths() {
    val policy = BusinessOriginPolicy("http", "127.0.0.1", 3080, "/dashboard")

    assertNull(policy.resolveTargetUrlOrNull(null))
    assertNull(policy.resolveTargetUrlOrNull("  "))
    assertEquals("http://127.0.0.1:3080/tasks/42?tab=diff#top", policy.resolveTargetUrlOrNull("/tasks/42?tab=diff#top"))
    assertEquals("http://127.0.0.1:3080/tasks/42", policy.resolveTargetUrlOrNull("tasks/42"))

    assertNull(policy.resolveTargetUrlOrNull("https://evil.example.com/"))
    assertNull(policy.resolveTargetUrlOrNull("//evil.example.com/"))
    assertNull(policy.resolveTargetUrlOrNull("javascript:alert(1)"))
    assertNull(policy.resolveTargetUrlOrNull("/auth/login"))
    assertNull(policy.resolveTargetUrlOrNull("/auth/logged-out"))
  }
}
