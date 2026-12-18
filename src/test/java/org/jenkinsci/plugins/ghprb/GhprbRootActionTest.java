package org.jenkinsci.plugins.ghprb;

import com.coravy.hudson.plugins.github.GithubProjectProperty;
import hudson.model.FreeStyleProject;
import hudson.plugins.git.GitSCM;
import org.joda.time.DateTime;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.jvnet.hudson.test.JenkinsRule;
import org.kohsuke.github.GHCommitPointer;
import org.kohsuke.github.GHEventPayload.IssueComment;
import org.kohsuke.github.GHEventPayload.PullRequest;
import org.kohsuke.github.GHEventPayload.PullRequestReview;
import org.kohsuke.github.GHIssueComment;
import org.kohsuke.github.GHPullRequest;
import org.kohsuke.github.GHPullRequestReview;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GHUser;
import org.kohsuke.github.GitHub;
import org.kohsuke.stapler.StaplerRequest;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.runners.MockitoJUnitRunner;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.net.URLEncoder;

import static com.google.common.collect.Lists.newArrayList;
import static org.fest.assertions.Assertions.assertThat;
import static org.kohsuke.github.GHIssueState.OPEN;
import static org.mockito.BDDMockito.given;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@RunWith(MockitoJUnitRunner.class)
public class GhprbRootActionTest {

    @Mock
    protected GHCommitPointer commitPointer;

    @Mock
    protected GHPullRequest ghPullRequest;

    @Mock
    protected GhprbGitHub ghprbGitHub;

    @Mock
    protected GHRepository ghRepository;

    @Mock
    protected GHUser ghUser;

    @Rule
    public JenkinsRule jenkinsRule = new JenkinsRule();

    @Mock
    private StaplerRequest req;

    private BufferedReader br;

    private GhprbTrigger trigger;

    private final int prId = 1;

    @Before
    public void setup() throws Exception {
        trigger = GhprbTestUtil.getTrigger();
        GitHub gitHub = trigger.getGitHub();

        given(gitHub.getRepository(anyString())).willReturn(ghRepository);
        given(commitPointer.getRef()).willReturn("ref");
        given(ghRepository.getName()).willReturn("dropwizard");

        GhprbTestUtil.mockPR(ghPullRequest, commitPointer, new DateTime(), new DateTime().plusDays(1));

        given(ghRepository.getPullRequests(eq(OPEN))).willReturn(newArrayList(ghPullRequest)).willReturn(newArrayList(ghPullRequest));

        given(ghPullRequest.getUser()).willReturn(ghUser);
        given(ghUser.getEmail()).willReturn("email@email.com");
        given(ghUser.getLogin()).willReturn("user");
        given(ghUser.getName()).willReturn("User");


        GhprbTestUtil.mockCommitList(ghPullRequest);
    }

    @Test
    public void testUrlEncoded() throws Exception {
        // GIVEN
        FreeStyleProject project = jenkinsRule.createFreeStyleProject("testUrlEncoded");

        doReturn(project).when(trigger).getActualProject();
        doReturn(true).when(trigger).getUseGitHubHooks();

        given(commitPointer.getSha()).willReturn("sha1");
        GhprbTestUtil.setupGhprbTriggerDescriptor(null);
        project.addProperty(new GithubProjectProperty("https://github.com/user/dropwizard"));
        given(ghPullRequest.getId()).willReturn((long) prId);
        given(ghPullRequest.getNumber()).willReturn(prId);
        given(ghRepository.getPullRequest(prId)).willReturn(ghPullRequest);
        Ghprb ghprb = spy(new Ghprb(trigger));
        doReturn(ghprbGitHub).when(ghprb).getGitHub();
        doReturn(true).when(ghprb).isAdmin(Mockito.any(GHUser.class));

        trigger.start(project, true);
        trigger.setHelper(ghprb);

        project.addTrigger(trigger);
        GitSCM scm = GhprbTestUtil.provideGitSCM();
        project.setScm(scm);

        GhprbTestUtil.triggerRunAndWait(10, trigger, project);

        assertThat(project.getBuilds().toArray().length).isEqualTo(0);

        BufferedReader br = new BufferedReader(new StringReader(
                "payload=" + URLEncoder.encode(GhprbTestUtil.PAYLOAD, "UTF-8")));


        given(req.getContentType()).willReturn("application/x-www-form-urlencoded");
        given(req.getParameter("payload")).willReturn(GhprbTestUtil.PAYLOAD);
        given(req.getHeader("X-GitHub-Event")).willReturn("issue_comment");
        given(req.getReader()).willReturn(br);
        given(req.getCharacterEncoding()).willReturn("UTF-8");


        StringReader brTest = new StringReader(GhprbTestUtil.PAYLOAD);

        IssueComment issueComment = spy(GitHub.connectAnonymously().parseEventPayload(brTest, IssueComment.class));
        brTest.close();

        GHIssueComment ghIssueComment = spy(issueComment.getComment());

        Mockito.when(issueComment.getComment()).thenReturn(ghIssueComment);
        Mockito.doReturn(ghUser).when(ghIssueComment).getUser();


        given(trigger.getGitHub().parseEventPayload(Mockito.any(Reader.class), Mockito.eq(IssueComment.class))).willReturn(issueComment);

        GhprbRootAction ra = new GhprbRootAction();
        ra.doIndex(req, null);
        // handles race condition around starting and finishing builds. Give the system time
        // to finish indexing, create a build, queue it, and run it.
        int count = 0;
        while (count < 5 && project.getBuilds().toArray().length == 0) {
            GhprbTestUtil.waitForBuildsToFinish(project);
            Thread.sleep(50);
            count = count + 1;
        }

        assertThat(project.getBuilds().toArray().length).isEqualTo(1);
    }

    @Test
    public void disabledJobsDontBuild() throws Exception {
        // GIVEN
        FreeStyleProject project = jenkinsRule.createFreeStyleProject("disabledJobsDontBuild");
        doReturn(project).when(trigger).getActualProject();

        given(commitPointer.getSha()).willReturn("sha1");
        GhprbTestUtil.setupGhprbTriggerDescriptor(null);
        project.addProperty(new GithubProjectProperty("https://github.com/user/dropwizard"));
        given(ghPullRequest.getId()).willReturn((long) prId);
        given(ghPullRequest.getNumber()).willReturn(prId);
        given(ghRepository.getPullRequest(prId)).willReturn(ghPullRequest);
        Ghprb ghprb = spy(new Ghprb(trigger));
        doReturn(ghprbGitHub).when(ghprb).getGitHub();
        trigger.start(project, true);
        trigger.setHelper(ghprb);

        project.addTrigger(trigger);
        GitSCM scm = GhprbTestUtil.provideGitSCM();
        project.setScm(scm);

        GhprbTestUtil.triggerRunAndWait(10, trigger, project);

        assertThat(project.getBuilds().toArray().length).isEqualTo(1);

        project.disable();

        BufferedReader br = new BufferedReader(new StringReader(
                "payload=" + URLEncoder.encode(GhprbTestUtil.PAYLOAD, "UTF-8")));

        given(req.getContentType()).willReturn("application/x-www-form-urlencoded");
        given(req.getParameter("payload")).willReturn(GhprbTestUtil.PAYLOAD);
        given(req.getHeader("X-GitHub-Event")).willReturn("issue_comment");
        given(req.getReader()).willReturn(br);
        given(req.getCharacterEncoding()).willReturn("UTF-8");

        GhprbRootAction ra = new GhprbRootAction();
        ra.doIndex(req, null);
        GhprbTestUtil.waitForBuildsToFinish(project);

        assertThat(project.getBuilds().toArray().length).isEqualTo(1);
    }

    @Test
    public void testJson() throws Exception {
        given(req.getContentType()).willReturn("application/json");
        given(req.getHeader("X-GitHub-Event")).willReturn("issue_comment");

        // convert String into InputStream
        InputStream is = new ByteArrayInputStream(GhprbTestUtil.PAYLOAD.getBytes());
        // read it with BufferedReader
        br = spy(new BufferedReader(new InputStreamReader(is)));

        given(req.getReader()).willReturn(br);

        GhprbRootAction ra = new GhprbRootAction();
        ra.doIndex(req, null);

        verify(br, times(1)).close();
    }

    @Test
    public void testPullRequestReview() throws Exception {
        // GIVEN
        FreeStyleProject project = jenkinsRule.createFreeStyleProject("testPullRequestReview");
        doReturn(project).when(trigger).getActualProject();
        doReturn(true).when(trigger).getUseGitHubHooks();

        given(commitPointer.getSha()).willReturn("sha1");
        GhprbTestUtil.setupGhprbTriggerDescriptor(null);
        project.addProperty(new GithubProjectProperty("https://github.com/user/dropwizard"));
        given(ghPullRequest.getId()).willReturn((long) prId);
        given(ghPullRequest.getNumber()).willReturn(prId);
        given(ghRepository.getPullRequest(prId)).willReturn(ghPullRequest);
        Ghprb ghprb = spy(new Ghprb(trigger));
        doReturn(ghprbGitHub).when(ghprb).getGitHub();
        doReturn(true).when(ghprb).isAdmin(Mockito.any(GHUser.class));

        trigger.start(project, true);
        trigger.setHelper(ghprb);

        project.addTrigger(trigger);
        GitSCM scm = GhprbTestUtil.provideGitSCM();
        project.setScm(scm);

        GhprbTestUtil.triggerRunAndWait(10, trigger, project);

        assertThat(project.getBuilds().toArray().length).isEqualTo(0);

        // Create a pull_request_review payload
        String reviewPayload = "{"
                + "  \"action\": \"submitted\","
                + "  \"pull_request\": {"
                + "    \"url\": \"https://api.github.com/repos/user/dropwizard/pulls/1\","
                + "    \"html_url\": \"https://github.com/user/dropwizard/pull/1\","
                + "    \"diff_url\": \"https://github.com/user/dropwizard/pull/1.diff\","
                + "    \"patch_url\": \"https://github.com/user/dropwizard/pull/1.patch\","
                + "    \"id\": 1,"
                + "    \"number\": 1,"
                + "    \"title\": \"Test PR\","
                + "    \"user\": {"
                + "      \"login\": \"user\","
                + "      \"id\": 444444,"
                + "      \"avatar_url\": \"https://avatars.githubusercontent.com/u/444444?v=3\","
                + "      \"gravatar_id\": \"\","
                + "      \"url\": \"https://api.github.com/users/user\","
                + "      \"html_url\": \"https://github.com/user\","
                + "      \"followers_url\": \"https://api.github.com/users/user/followers\","
                + "      \"following_url\": \"https://api.github.com/users/user/following{/other_user}\","
                + "      \"gists_url\": \"https://api.github.com/users/user/gists{/gist_id}\","
                + "      \"starred_url\": \"https://api.github.com/users/user/starred{/owner}{/repo}\","
                + "      \"subscriptions_url\": \"https://api.github.com/users/user/subscriptions\","
                + "      \"organizations_url\": \"https://api.github.com/users/user/orgs\","
                + "      \"repos_url\": \"https://api.github.com/users/user/repos\","
                + "      \"events_url\": \"https://api.github.com/users/user/events{/privacy}\","
                + "      \"received_events_url\": \"https://api.github.com/users/user/received_events\","
                + "      \"type\": \"User\","
                + "      \"site_admin\": false"
                + "    },"
                + "    \"body\": \"Test PR body\""
                + "  },"
                + "  \"review\": {"
                + "    \"id\": 1,"
                + "    \"user\": {"
                + "      \"login\": \"reviewer\","
                + "      \"id\": 555555,"
                + "      \"avatar_url\": \"https://avatars.githubusercontent.com/u/555555?v=3\","
                + "      \"gravatar_id\": \"\","
                + "      \"url\": \"https://api.github.com/users/reviewer\","
                + "      \"html_url\": \"https://github.com/reviewer\","
                + "      \"followers_url\": \"https://api.github.com/users/reviewer/followers\","
                + "      \"following_url\": \"https://api.github.com/users/reviewer/following{/other_user}\","
                + "      \"gists_url\": \"https://api.github.com/users/reviewer/gists{/gist_id}\","
                + "      \"starred_url\": \"https://api.github.com/users/reviewer/starred{/owner}{/repo}\","
                + "      \"subscriptions_url\": \"https://api.github.com/users/reviewer/subscriptions\","
                + "      \"organizations_url\": \"https://api.github.com/users/reviewer/orgs\","
                + "      \"repos_url\": \"https://api.github.com/users/reviewer/repos\","
                + "      \"events_url\": \"https://api.github.com/users/reviewer/events{/privacy}\","
                + "      \"received_events_url\": \"https://api.github.com/users/reviewer/received_events\","
                + "      \"type\": \"User\","
                + "      \"site_admin\": false"
                + "    },"
                + "    \"body\": \"LGTM\","
                + "    \"state\": \"approved\","
                + "    \"html_url\": \"https://github.com/user/dropwizard/pull/1#pullrequestreview-1\","
                + "    \"submitted_at\": \"2024-01-01T00:00:00Z\""
                + "  },"
                + "  \"repository\": {"
                + "    \"id\": 44444444,"
                + "    \"name\": \"Testing\","
                + "    \"full_name\": \"user/dropwizard\","
                + "    \"owner\": {"
                + "      \"login\": \"user\","
                + "      \"id\": 444444,"
                + "      \"avatar_url\": \"https://avatars.githubusercontent.com/u/444444?v=3\","
                + "      \"gravatar_id\": \"\","
                + "      \"url\": \"https://api.github.com/users/user\","
                + "      \"html_url\": \"https://github.com/user\","
                + "      \"followers_url\": \"https://api.github.com/users/user/followers\","
                + "      \"following_url\": \"https://api.github.com/users/user/following{/other_user}\","
                + "      \"gists_url\": \"https://api.github.com/users/user/gists{/gist_id}\","
                + "      \"starred_url\": \"https://api.github.com/users/user/starred{/owner}{/repo}\","
                + "      \"subscriptions_url\": \"https://api.github.com/users/user/subscriptions\","
                + "      \"organizations_url\": \"https://api.github.com/users/user/orgs\","
                + "      \"repos_url\": \"https://api.github.com/users/user/repos\","
                + "      \"events_url\": \"https://api.github.com/users/user/events{/privacy}\","
                + "      \"received_events_url\": \"https://api.github.com/users/user/received_events\","
                + "      \"type\": \"User\","
                + "      \"site_admin\": false"
                + "    },"
                + "    \"private\": false,"
                + "    \"html_url\": \"https://github.com/user/dropwizard\","
                + "    \"description\": \"\","
                + "    \"fork\": false,"
                + "    \"url\": \"https://api.github.com/repos/user/dropwizard\","
                + "    \"forks_url\": \"https://api.github.com/repos/user/dropwizard/forks\","
                + "    \"keys_url\": \"https://api.github.com/repos/user/dropwizard/keys{/key_id}\","
                + "    \"collaborators_url\": \"https://api.github.com/repos/user/dropwizard/collaborators{/collaborator}\","
                + "    \"teams_url\": \"https://api.github.com/repos/user/dropwizard/teams\","
                + "    \"hooks_url\": \"https://api.github.com/repos/user/dropwizard/hooks\","
                + "    \"issue_events_url\": \"https://api.github.com/repos/user/dropwizard/issues/events{/number}\","
                + "    \"events_url\": \"https://api.github.com/repos/user/dropwizard/events\","
                + "    \"assignees_url\": \"https://api.github.com/repos/user/dropwizard/assignees{/user}\","
                + "    \"branches_url\": \"https://api.github.com/repos/user/dropwizard/branches{/branch}\","
                + "    \"tags_url\": \"https://api.github.com/repos/user/dropwizard/tags{/tag}\","
                + "    \"blobs_url\": \"https://api.github.com/repos/user/dropwizard/git/blobs{/sha}\","
                + "    \"git_tags_url\": \"https://api.github.com/repos/user/dropwizard/git/tags{/sha}\","
                + "    \"git_refs_url\": \"https://api.github.com/repos/user/dropwizard/git/refs{/sha}\","
                + "    \"trees_url\": \"https://api.github.com/repos/user/dropwizard/git/trees{/sha}\","
                + "    \"statuses_url\": \"https://api.github.com/repos/user/dropwizard/statuses/{sha}\","
                + "    \"languages_url\": \"https://api.github.com/repos/user/dropwizard/languages\","
                + "    \"stargazers_url\": \"https://api.github.com/repos/user/dropwizard/stargazers\","
                + "    \"contributors_url\": \"https://api.github.com/repos/user/dropwizard/contributors\","
                + "    \"subscribers_url\": \"https://api.github.com/repos/user/dropwizard/subscribers\","
                + "    \"subscription_url\": \"https://api.github.com/repos/user/dropwizard/subscription\","
                + "    \"commits_url\": \"https://api.github.com/repos/user/dropwizard/commits{/sha}\","
                + "    \"git_commits_url\": \"https://api.github.com/repos/user/dropwizard/git/commits{/sha}\","
                + "    \"comments_url\": \"https://api.github.com/repos/user/dropwizard/comments{/number}\","
                + "    \"issue_comment_url\": \"https://api.github.com/repos/user/dropwizard/issues/comments{/number}\","
                + "    \"contents_url\": \"https://api.github.com/repos/user/dropwizard/contents/{path}\","
                + "    \"compare_url\": \"https://api.github.com/repos/user/dropwizard/compare/{base}...{head}\","
                + "    \"merges_url\": \"https://api.github.com/repos/user/dropwizard/merges\","
                + "    \"archive_url\": \"https://api.github.com/repos/user/dropwizard/{archive_format}{/ref}\","
                + "    \"downloads_url\": \"https://api.github.com/repos/user/dropwizard/downloads\","
                + "    \"issues_url\": \"https://api.github.com/repos/user/dropwizard/issues{/number}\","
                + "    \"pulls_url\": \"https://api.github.com/repos/user/dropwizard/pulls{/number}\","
                + "    \"milestones_url\": \"https://api.github.com/repos/user/dropwizard/milestones{/number}\","
                + "    \"notifications_url\": \"https://api.github.com/users/user/notifications{?since,all,participating}\","
                + "    \"labels_url\": \"https://api.github.com/repos/user/dropwizard/labels{/name}\","
                + "    \"releases_url\": \"https://api.github.com/repos/user/dropwizard/releases{/id}\","
                + "    \"created_at\": \"2014-07-23T15:52:14Z\","
                + "    \"updated_at\": \"2014-09-04T21:10:34Z\","
                + "    \"pushed_at\": \"2015-01-14T14:13:58Z\","
                + "    \"git_url\": \"git://github.com/user/dropwizard.git\","
                + "    \"ssh_url\": \"git@github.com:user/dropwizard.git\","
                + "    \"clone_url\": \"https://github.com/user/dropwizard.git\","
                + "    \"svn_url\": \"https://github.com/user/dropwizard\","
                + "    \"homepage\": null,"
                + "    \"size\": 20028,"
                + "    \"stargazers_count\": 0,"
                + "    \"watchers_count\": 0,"
                + "    \"language\": \"JavaScript\","
                + "    \"has_issues\": true,"
                + "    \"has_downloads\": true,"
                + "    \"has_wiki\": true,"
                + "    \"has_pages\": false,"
                + "    \"forks_count\": 0,"
                + "    \"mirror_url\": null,"
                + "    \"open_issues_count\": 1,"
                + "    \"forks\": 0,"
                + "    \"open_issues\": 1,"
                + "    \"watchers\": 0,"
                + "    \"default_branch\": \"master\""
                + "  },"
                + "  \"sender\": {"
                + "    \"login\": \"user\","
                + "    \"id\": 444444,"
                + "    \"avatar_url\": \"https://avatars.githubusercontent.com/u/444444?v=3\","
                + "    \"gravatar_id\": \"\","
                + "    \"url\": \"https://api.github.com/users/user\","
                + "    \"html_url\": \"https://github.com/user\","
                + "      \"following_url\": \"https://api.github.com/users/user/following{/other_user}\","
                + "      \"gists_url\": \"https://api.github.com/users/user/gists{/gist_id}\","
                + "      \"starred_url\": \"https://api.github.com/users/user/starred{/owner}{/repo}\","
                + "      \"subscriptions_url\": \"https://api.github.com/users/user/subscriptions\","
                + "      \"organizations_url\": \"https://api.github.com/users/user/orgs\","
                + "      \"repos_url\": \"https://api.github.com/users/user/repos\","
                + "      \"events_url\": \"https://api.github.com/users/user/events{/privacy}\","
                + "      \"received_events_url\": \"https://api.github.com/users/user/received_events\","
                + "      \"type\": \"User\","
                + "      \"site_admin\": false"
                + "  }"
                + "}";

        BufferedReader br = new BufferedReader(new StringReader(
                "payload=" + URLEncoder.encode(reviewPayload, "UTF-8")));

        given(req.getContentType()).willReturn("application/x-www-form-urlencoded");
        given(req.getParameter("payload")).willReturn(reviewPayload);
        given(req.getHeader("X-GitHub-Event")).willReturn("pull_request_review");
        given(req.getReader()).willReturn(br);
        given(req.getCharacterEncoding()).willReturn("UTF-8");

        // Mock the authenticated PullRequestReview parsing
        PullRequestReview pullRequestReview = Mockito.mock(PullRequestReview.class);
        GHPullRequestReview review = Mockito.mock(GHPullRequestReview.class);
        given(pullRequestReview.getAction()).willReturn("submitted");
        given(pullRequestReview.getPullRequest()).willReturn(ghPullRequest);
        given(pullRequestReview.getRepository()).willReturn(ghRepository);
        given(pullRequestReview.getReview()).willReturn(review);
        given(review.getUser()).willReturn(ghUser);
        given(trigger.getGitHub().parseEventPayload(Mockito.any(Reader.class), Mockito.eq(PullRequestReview.class)))
                .willReturn(pullRequestReview);

        GhprbRootAction ra = new GhprbRootAction();
        ra.doIndex(req, null);
        // handles race condition around starting and finishing builds. Give the system time
        // to finish indexing, create a build, queue it, and run it.
        int count = 0;
        while (count < 5 && project.getBuilds().toArray().length == 0) {
            GhprbTestUtil.waitForBuildsToFinish(project);
            Thread.sleep(50);
            count = count + 1;
        }

        assertThat(project.getBuilds().toArray().length).isEqualTo(1);
    }
}