registerSettingsPage(() => (
  <Page>
    <Section title="Stride Pulse">
      <Text>Tap Start sharing on your watch to send fresh pulse readings to your Stride relay. Tap Stop sharing when you finish.</Text>
      <TextInput label="Relay HTTPS address" settingsKey="relay" placeholder="https://your-relay.example" />
      <TextInput label="Fitbit write token" type="password" settingsKey="writeToken" />
      <Text>Use the dedicated Fitbit write token from your own relay. Keep the token private.</Text>
    </Section>
  </Page>
));
