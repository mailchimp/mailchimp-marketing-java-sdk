// Integration tests for com.mailchimp:mailchimp-marketing.
//
// These tests use the SDK published to a local Maven repository (see ../run.sh)
// and make real requests to https://api.mailchimp.com. They run in order because
// later steps use IDs from earlier ones, and they clean up the member and contact
// they create.
package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mailchimp.marketing.MailchimpClient;
import com.mailchimp.marketing.resources.audiences.requests.CreateAudienceContactRequest;
import com.mailchimp.marketing.resources.audiences.requests.PatchAudienceContactRequest;
import com.mailchimp.marketing.resources.audiences.types.CreateAudienceContactRequestEmailChannel;
import com.mailchimp.marketing.resources.audiences.types.CreateAudienceContactRequestEmailChannelMarketingConsent;
import com.mailchimp.marketing.resources.audiences.types.CreateAudienceContactRequestEmailChannelMarketingConsentStatus;
import com.mailchimp.marketing.resources.audiences.types.PatchAudienceContactRequestMergeFieldsValue;
import com.mailchimp.marketing.resources.batches.requests.ListBatchesRequest;
import com.mailchimp.marketing.resources.ecommerce.requests.ListStoresEcommerceRequest;
import com.mailchimp.marketing.resources.lists.requests.CreateListsRequest;
import com.mailchimp.marketing.resources.lists.requests.CreateMemberListsRequest;
import com.mailchimp.marketing.resources.lists.requests.ListListsRequest;
import com.mailchimp.marketing.resources.lists.types.CreateListsRequestCampaignDefaults;
import com.mailchimp.marketing.resources.lists.types.CreateListsRequestContact;
import com.mailchimp.marketing.resources.lists.types.CreateMemberListsRequestStatus;
import com.mailchimp.marketing.resources.ping.types.ListPingResponse;
import com.mailchimp.marketing.types.AudiencesContact;
import com.mailchimp.marketing.types.AudiencesContactMergeFieldsValue;
import com.mailchimp.marketing.types.AudiencesContactSource;
import com.mailchimp.marketing.types.Batch;
import com.mailchimp.marketing.types.ECommerceStore;
import com.mailchimp.marketing.types.ListMembers;
import com.mailchimp.marketing.types.ListMembersStatus;
import com.mailchimp.marketing.types.SubscriberList;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;

@DisplayName("Mailchimp Marketing API")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MailchimpMarketingIntegrationTest {
    // Tag each run's addresses so parallel or repeated runs never collide.
    private static final String RUN_ID = runId();

    private String baseEmail;
    private MailchimpClient client;
    private String memberEmail;
    private String contactEmail;

    // An audience's ID is the same as its list's ID.
    private String listId;
    private String contactId;
    private boolean memberCreated = false;
    private boolean memberDeleted = false;
    private boolean contactForgotten = false;

    @BeforeAll
    void setUp() {
        String token = System.getenv("MAILCHIMP_MARKETING_INTEGRATION_TEST_TOKEN");
        baseEmail = System.getenv("MAILCHIMP_MARKETING_INTEGRATION_TEST_EMAIL");
        if (isBlank(token) || isBlank(baseEmail)) {
            throw new IllegalStateException(
                    "MAILCHIMP_MARKETING_INTEGRATION_TEST_TOKEN and MAILCHIMP_MARKETING_INTEGRATION_TEST_EMAIL must be set");
        }

        client = MailchimpClient.builder().token(token).build();
        memberEmail = taggedEmail("member");
        contactEmail = taggedEmail("contact");

        System.out.println("Member: " + memberEmail);
        System.out.println("Contact: " + contactEmail);
    }

    // If a step fails partway through, still remove what this run created.
    @AfterAll
    void cleanUp() {
        if (contactId != null && !contactForgotten) {
            try {
                client.audiences().postAudiencesContactsActionsForget(listId, contactId);
            } catch (Exception error) {
                System.err.println("Cleanup: forgetting the contact failed: " + error);
            }
        }
        if (memberCreated && !memberDeleted) {
            try {
                client.lists().createMemberActionDeletePermanent(listId, subscriberHash(memberEmail));
            } catch (Exception error) {
                System.err.println("Cleanup: deleting the member failed: " + error);
            }
        }
    }

    @Test
    @Order(1)
    @DisplayName("GET /3.0/ping")
    void ping() {
        ListPingResponse response = client.ping().list();
        assertTrue(response.getHealthStatus().isPresent(), "ping returned no health_status");
    }

    @Test
    @Order(2)
    @DisplayName("GET /3.0/lists, creating a list if there are none")
    void listsOrCreateList() {
        List<SubscriberList> page = client.lists()
                .list(ListListsRequest.builder().count(1).build())
                .getItems();

        if (!page.isEmpty() && page.get(0).getId().isPresent()) {
            listId = page.get(0).getId().get();
            return;
        }

        String[] parts = baseEmail.split("@", 2);
        SubscriberList created = client.lists()
                .create(CreateListsRequest.builder()
                        .campaignDefaults(CreateListsRequestCampaignDefaults.builder()
                                .fromEmail(parts[0] + "@" + parts[1])
                                .fromName("Mailchimp SDK integration tests")
                                .language("en")
                                .subject("SDK integration tests")
                                .build())
                        .contact(CreateListsRequestContact.builder()
                                .address1("405 N Angier Ave NE")
                                .city("Atlanta")
                                .company("Mailchimp")
                                .country("US")
                                .state("GA")
                                .zip("30308")
                                .build())
                        .emailTypeOption(false)
                        .name("SDK integration tests")
                        .permissionReminder(
                                "You are receiving this because this address is used for SDK integration tests.")
                        .build());
        assertTrue(created.getId().isPresent(), "creating a list returned no id");
        listId = created.getId().get();
    }

    @Test
    @Order(3)
    @DisplayName("GET /3.0/lists/{list_id}")
    void getList() {
        SubscriberList list = client.lists().get(listId);
        assertEquals(listId, list.getId().orElse(null));
    }

    @Test
    @Order(4)
    @DisplayName("POST /3.0/lists/{list_id}/members")
    void createMember() {
        ListMembers member = client.lists()
                .createMember(
                        listId,
                        CreateMemberListsRequest.builder()
                                .emailAddress(memberEmail)
                                .status(CreateMemberListsRequestStatus.SUBSCRIBED)
                                .build());
        memberCreated = true;
        assertEquals(
                memberEmail, member.getEmailAddress().map(email -> email.toLowerCase(Locale.ROOT)).orElse(null));
        assertEquals(ListMembersStatus.SUBSCRIBED, member.getStatus().orElse(null));
    }

    @Test
    @Order(5)
    @DisplayName("POST /3.0/audiences/{audience_id}/contacts")
    void createContact() {
        AudiencesContact contact = client.audiences()
                .createAudienceContact(
                        listId,
                        CreateAudienceContactRequest.builder()
                                .emailChannel(CreateAudienceContactRequestEmailChannel.builder()
                                        .email(contactEmail)
                                        .marketingConsent(
                                                CreateAudienceContactRequestEmailChannelMarketingConsent.builder()
                                                        .status(
                                                                CreateAudienceContactRequestEmailChannelMarketingConsentStatus
                                                                        .CONFIRMED)
                                                        .build())
                                        .build())
                                .build());
        assertTrue(contact.getId().isPresent(), "creating a contact returned no id");
        contactId = contact.getId().get();
    }

    @Test
    @Order(6)
    @DisplayName("GET /3.0/audiences/{audience_id}/contacts/{contact_id} has source API - Generic")
    void getContact() {
        AudiencesContact contact = client.audiences().getAudienceContact(listId, contactId);
        assertEquals(contactId, contact.getId().orElse(null));
        assertEquals(
                "API - Generic",
                contact.getSource().flatMap(AudiencesContactSource::getName).orElse(null));
    }

    @Test
    @Order(7)
    @DisplayName("PATCH /3.0/audiences/{audience_id}/contacts/{contact_id} sets FNAME")
    void patchContact() {
        AudiencesContact contact = client.audiences()
                .patchAudienceContact(
                        listId,
                        contactId,
                        PatchAudienceContactRequest.builder()
                                .mergeFields(Collections.singletonMap(
                                        "FNAME", PatchAudienceContactRequestMergeFieldsValue.of("Freddie")))
                                .build());
        Map<String, AudiencesContactMergeFieldsValue> mergeFields =
                contact.getMergeFields().orElse(Collections.emptyMap());
        AudiencesContactMergeFieldsValue firstName = mergeFields.get("FNAME");
        assertNotNull(firstName, "the contact has no FNAME merge field");
        assertEquals("Freddie", firstName.get());
    }

    @Test
    @Order(8)
    @DisplayName("POST /3.0/audiences/{audience_id}/contacts/{contact_id}/actions/forget")
    void forgetContact() {
        client.audiences().postAudiencesContactsActionsForget(listId, contactId);
        contactForgotten = true;
    }

    @Test
    @Order(9)
    @DisplayName("POST /3.0/lists/{list_id}/members/{subscriber_hash}/actions/delete-permanent")
    void deleteMemberPermanently() {
        client.lists().createMemberActionDeletePermanent(listId, subscriberHash(memberEmail));
        memberDeleted = true;
    }

    @Test
    @Order(10)
    @DisplayName("GET /3.0/batches")
    void listBatches() {
        List<Batch> page = client.batches()
                .list(ListBatchesRequest.builder().count(1).build())
                .getItems();
        assertNotNull(page);
    }

    @Test
    @Order(11)
    @DisplayName("GET /3.0/ecommerce/stores")
    void listStores() {
        List<ECommerceStore> page = client.ecommerce()
                .listStores(ListStoresEcommerceRequest.builder().count(1).build())
                .getItems();
        assertNotNull(page);
    }

    private static String runId() {
        String githubRunId = System.getenv("GITHUB_RUN_ID");
        if (isBlank(githubRunId)) {
            return String.valueOf(System.currentTimeMillis());
        }
        String attempt = System.getenv("GITHUB_RUN_ATTEMPT");
        return githubRunId + "-" + (isBlank(attempt) ? "1" : attempt);
    }

    private String taggedEmail(String tag) {
        String[] parts = baseEmail.split("@", 2);
        return (parts[0] + "+java-" + tag + "-" + RUN_ID + "@" + parts[1]).toLowerCase(Locale.ROOT);
    }

    private static String subscriberHash(String email) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(email.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
