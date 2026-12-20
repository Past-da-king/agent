# Exercise the release lane against a generated local project, with Apple and keychain actions replaced.
require 'tmpdir'
require 'xcodeproj'
require 'yaml'
require 'base64'
module UI
  def self.user_error!(message)
    raise message
  end
end

def default_platform(*) end
def platform(*) = yield
def desc(*) end
def lane(name, &block) = @beta = block
def app_store_connect_api_key(**args) = :offline
def create_keychain(**args) = @keychain = args.fetch(:name)
def import_certificate(**args)
  raise 'Wrong test identity' unless File.binread(args.fetch(:certificate_path)) == 'synthetic'
end
def get_provisioning_profile(**args)
  raise 'Unexpected profile' unless args.fetch(:api_key) == :offline && args.fetch(:cert_id) == 'offline'
  @ids << args.fetch(:app_identifier)
end
def build_app(**args)
  profiles = args.fetch(:export_options).fetch(:provisioningProfiles)
  project = Xcodeproj::Project.open(args.fetch(:project))
  raise 'Missing profiles' unless profiles.keys.sort == @ids.sort && profiles.length == 5
  project.targets.each do |target|
    config = target.build_configurations.find { |c| c.name == 'Release' }
    settings = config.build_settings
    raise 'Profile not bound' unless settings['PROVISIONING_PROFILE_SPECIFIER'] == profiles.fetch(settings['PRODUCT_BUNDLE_IDENTIFIER'])
    raise 'Wrong signing mode' unless settings['CODE_SIGN_STYLE'] == 'Manual'
  end
  'synthetic.ipa'
end
def upload_to_testflight(**args)
  raise 'External distribution' unless args.fetch(:distribute_external) == false && args.fetch(:ipa) == 'synthetic.ipa'
  @uploaded = true
end
def delete_keychain(name:)
  raise 'Wrong keychain' unless name == @keychain
  @closed = true
end

load 'fastlane/Fastfile'
Dir.mktmpdir do |root|
  @ids = []
  Dir.mkdir(File.join(root, 'ios'))
  project = Xcodeproj::Project.new(File.join(root, 'ios', 'Agent.xcodeproj'))
  YAML.load_file('project.yml').fetch('targets').each do |name, target|
    next if name == 'AgentUITests'
    item = project.new_target(name == 'Agent' ? :application : :app_extension, name, :ios, '17.0')
    item.build_configurations.each { |cfg| cfg.build_settings['PRODUCT_BUNDLE_IDENTIFIER'] = target.dig('settings', 'base', 'PRODUCT_BUNDLE_IDENTIFIER') }
  end
  project.save
  ENV.update('GITHUB_WORKSPACE' => root, 'GITHUB_EVENT_NAME' => 'push', 'GITHUB_REF' => 'refs/heads/ios',
    'GITHUB_REPOSITORY' => 'Past-da-king/agent', 'APPLE_TEAM_ID' => 'SAMPLE0000',
    'DIST_P12_BASE64' => Base64.strict_encode64('synthetic'), 'DIST_CERT_ID' => 'offline',
    'DIST_P12_PASSWORD' => 'offline', 'ASC_KEY_ID' => 'offline', 'ASC_ISSUER_ID' => 'offline', 'ASC_KEY_P8_BASE64' => 'offline')
  @beta.call
  raise 'Lane did not finish' unless @uploaded && @closed
end
puts 'Offline release rehearsal passed'
