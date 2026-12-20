require 'yaml'

project = YAML.load_file('project.yml')
workflow = YAML.load_file('../.github/workflows/ios.yml')
targets = project.fetch('targets')
bundle = 'com.past9.agent.ios'
{ 'Agent' => bundle, 'AgentWidget' => "#{bundle}.widget", 'AgentShare' => "#{bundle}.share", 'AgentBroadcast' => "#{bundle}.broadcast", 'AgentNotify' => "#{bundle}.notify" }.each do |target, id|
  abort "Wrong ID for #{target}" unless targets.dig(target, 'settings', 'base', 'PRODUCT_BUNDLE_IDENTIFIER') == id
end
%w[Agent AgentShare AgentBroadcast AgentNotify].each do |target|
  abort "Wrong group for #{target}" unless targets.dig(target, 'entitlements', 'properties', 'com.apple.security.application-groups') == ["group.#{bundle}"]
end
events = workflow['on'] || workflow[true]
abort 'Release must stay on ios' unless events.keys == ['push'] && events.dig('push', 'branches') == ['ios']
beta = workflow.fetch('jobs').fetch('testflight')
abort 'Missing release environment' unless beta['environment'] == 'ios-testflight' && beta['needs'] == 'simulator'
abort 'Missing release gate' unless beta['if'].include?("vars.IOS_BETA_ENABLED == 'true'") && beta['if'].include?("'[testflight] '")
abort 'Simulator must remain unsigned' if workflow.dig('jobs', 'simulator').to_s.include?('secrets.')
env = beta['steps'].last.fetch('env')
%w[APPLE_TEAM_ID ASC_KEY_ID ASC_ISSUER_ID ASC_KEY_P8_BASE64 DIST_P12_BASE64 DIST_P12_PASSWORD DIST_CERT_ID].each do |name|
  abort "Missing #{name}" unless env[name] == "${{ secrets.#{name} }}"
end
abort 'APNs keys must stay on the node' if env.keys.any? { |name| name.include?('APNS') }
puts 'Release gate and signing configuration passed'
