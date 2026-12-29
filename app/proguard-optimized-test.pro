# Test-only compile-time Error Prone annotations in AndroidX Test.
# R8 suggests these exact rules; the annotations are not used at runtime.
-dontwarn com.google.errorprone.annotations.CanIgnoreReturnValue
-dontwarn com.google.errorprone.annotations.MustBeClosed
