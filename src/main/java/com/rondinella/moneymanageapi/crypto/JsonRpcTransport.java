package com.rondinella.moneymanageapi.crypto;

import java.io.IOException;

/**
 * Posts a JSON-RPC request to a node of a public chain and gives the body of the answer. Only the server calls a node
 * ({@link HttpJsonRpcTransport}); the tests give recorded answers.
 */
public interface JsonRpcTransport {

  /** the body of the answer; an IOException when the node cannot be reached or does not answer 200 */
  String post(String url, String body) throws IOException;
}
