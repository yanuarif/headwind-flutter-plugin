import 'package:flutter_test/flutter_test.dart';
import 'package:headwind_plugin_example/main.dart';

void main() {
  testWidgets('renders Headwind MDM example controls', (tester) async {
    await tester.pumpWidget(const HeadwindExampleApp());

    expect(find.text('Headwind MDM Example'), findsOneWidget);
    expect(find.text('Connect'), findsOneWidget);
    expect(find.text('Refresh'), findsOneWidget);
    expect(find.text('Read from SDK only'), findsOneWidget);
    expect(find.text('api_base_url'), findsOneWidget);
    expect(find.text('app_color'), findsOneWidget);
    expect(find.text('route_auto_sync_time'), findsOneWidget);
  });
}
