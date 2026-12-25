// The addresses of the back office, such as /sales, exist only in the browser. S3 has one page for all of them.
function handler(event) {
  const request = event.request;
  if (!request.uri.includes(".")) {
    request.uri = "/index.html";
  }
  return request;
}
