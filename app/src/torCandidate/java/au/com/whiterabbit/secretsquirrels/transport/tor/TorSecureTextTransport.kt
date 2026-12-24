package au.com.whiterabbit.secretsquirrels.transport.tor

import au.com.whiterabbit.secretsquirrels.transport.SecureTextTransport

/**
 * Candidate-build entry point loaded by SecureTextBridge. Default builds do
 * not compile this class or the OpenMLS/Tor dependencies.
 */
object TorSecureTextTransport : SecureTextTransport by TorSecureTextTransportImpl(TorRelayClient())
