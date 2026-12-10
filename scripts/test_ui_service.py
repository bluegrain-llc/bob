import io
import json
import unittest
import urllib.error
import check_ui_service


class Response(io.BytesIO):
    status = 200


class UiServiceTest(unittest.TestCase):
    def response(self, **overrides):
        value = dict(protocol=1, tool='app.ui', operations=sorted(check_ui_service.OPERATIONS), enabled=True, catalog='native_on_demand')
        value.update(overrides)
        return Response(json.dumps(value).encode())

    def test_paid_and_free_backends_advertise_protocol_without_ui_dump(self):
        for paid in [True,False]:
            def opener(request, timeout):
                self.assertEqual(request.full_url,'https://example.test/garage/v1/ui')
                self.assertEqual(request.headers['Authorization'],'Bearer '+'t'*32)
                return self.response(enabled=paid)
            self.assertEqual(check_ui_service.check('https://example.test/garage','t'*32,opener)['enabled'],paid)

    def test_missing_backend_or_missing_navigation_blocks_publication_without_secrets(self):
        def missing(request, timeout):
            raise urllib.error.HTTPError(request.full_url,404,'secret-should-not-leak',{},None)
        with self.assertRaisesRegex(ValueError,'deploy the matching backend') as caught:
            check_ui_service.check('https://example.test','t'*32,missing)
        self.assertNotIn('secret',str(caught.exception))
        with self.assertRaisesRegex(ValueError,'incompatible'):
            check_ui_service.check('https://example.test','t'*32,lambda *a,**k:self.response(operations=['list','search']))

if __name__ == '__main__': unittest.main()
