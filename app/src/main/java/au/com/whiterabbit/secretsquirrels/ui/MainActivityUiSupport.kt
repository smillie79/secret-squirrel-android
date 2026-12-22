package au.com.whiterabbit.secretsquirrels.ui

import au.com.whiterabbit.secretsquirrels.MainActivity

/** Named alias for the MainActivity receiver inside nested lambdas. */
internal val MainActivity.self: MainActivity get() = this
